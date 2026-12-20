package hub

import (
	"crypto/rand"
	"crypto/subtle"
	"encoding/hex"
	"encoding/json"
	"errors"
	"math/big"
	"net/http"
	"strings"
	"sync"
	"time"

	"cuesync-relay/internal/media"
	"cuesync-relay/internal/protocol"

	"github.com/gorilla/websocket"
)

const (
	codeAlphabet        = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
	maxMessageBytes     = 512 * 1024 // 512 KB max JSON WS frame
	writeWait           = 10 * time.Second
	pongWait            = 45 * time.Second
	pingPeriod          = 20 * time.Second
	hostGracePeriod     = 30 * time.Second
	roomIdleTTL         = 2 * time.Hour
	sendQueueCapacity   = 64
	maxRooms            = 150
	maxMembersPerRoom   = 32
	maxTotalClients     = 512
	maxMsgsPerSec       = 40
	maxFailedAuthPerCon = 8
)

var upgrader = websocket.Upgrader{
	ReadBufferSize:  4096,
	WriteBufferSize: 4096,
	CheckOrigin: func(r *http.Request) bool {
		// Native Android clients authenticate with room codes & tokens, not cookies
		return true
	},
}

type Client struct {
	hub              *Hub
	conn             *websocket.Conn
	send             chan []byte
	mu               sync.Mutex
	closed           bool
	id               string
	token            string
	deviceName       string
	role             string
	roomCode         string
	consentGranted   bool
	rootPowerAllowed bool
	failedAuthCount  int
}

func (c *Client) sendEnvelope(env protocol.Envelope) bool {
	data, err := json.Marshal(env)
	if err != nil {
		return false
	}
	return c.sendBytes(data)
}

func (c *Client) sendBytes(data []byte) bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.closed {
		return false
	}
	select {
	case c.send <- data:
		return true
	default:
		return false
	}
}

func (c *Client) close() {
	c.mu.Lock()
	if !c.closed {
		c.closed = true
		close(c.send)
	}
	c.mu.Unlock()
	_ = c.conn.Close()
}

type Room struct {
	code               string
	hostID             string
	hostToken          string
	hostDeviceName     string
	host               *Client
	hostOnline         bool
	hostDisconnectedAt time.Time
	members            map[string]*Client // clientID -> Client (members only)
	lastActivity       time.Time
}

type Hub struct {
	mu           sync.RWMutex
	rooms        map[string]*Room
	totalClients int
	mediaStore   *media.Store
}

func New(mediaStore *media.Store) *Hub {
	return &Hub{
		rooms:      make(map[string]*Room, 16),
		mediaStore: mediaStore,
	}
}

func (h *Hub) Stats() (rooms int, clients int) {
	h.mu.RLock()
	defer h.mu.RUnlock()
	return len(h.rooms), h.totalClients
}

func (h *Hub) AuthorizeHost(roomCode, token string) bool {
	roomCode = strings.ToUpper(strings.TrimSpace(roomCode))
	token = strings.TrimSpace(token)
	if roomCode == "" || token == "" {
		return false
	}
	h.mu.RLock()
	defer h.mu.RUnlock()
	room, ok := h.rooms[roomCode]
	if !ok {
		return false
	}
	return tokensEqual(room.hostToken, token)
}

func (h *Hub) AuthorizeParticipant(roomCode, token string) bool {
	roomCode = strings.ToUpper(strings.TrimSpace(roomCode))
	token = strings.TrimSpace(token)
	if roomCode == "" || token == "" {
		return false
	}
	h.mu.RLock()
	defer h.mu.RUnlock()
	room, ok := h.rooms[roomCode]
	if !ok {
		return false
	}
	if tokensEqual(room.hostToken, token) {
		return true
	}
	for _, m := range room.members {
		if tokensEqual(m.token, token) {
			return true
		}
	}
	return false
}

func (h *Hub) ServeWS(w http.ResponseWriter, r *http.Request) {
	h.mu.Lock()
	if h.totalClients >= maxTotalClients {
		h.mu.Unlock()
		http.Error(w, "server busy", http.StatusServiceUnavailable)
		return
	}
	h.totalClients++
	h.mu.Unlock()

	conn, err := upgrader.Upgrade(w, r, nil)
	if err != nil {
		h.mu.Lock()
		h.totalClients--
		h.mu.Unlock()
		return
	}

	client := &Client{
		hub:  h,
		conn: conn,
		send: make(chan []byte, sendQueueCapacity),
		id:   randomHex(8),
	}

	go client.writePump()
	client.readPump()
}

func (c *Client) readPump() {
	defer func() {
		c.hub.onDisconnect(c)
		c.close()
	}()

	c.conn.SetReadLimit(maxMessageBytes)
	_ = c.conn.SetReadDeadline(time.Now().Add(pongWait))
	c.conn.SetPongHandler(func(string) error {
		return c.conn.SetReadDeadline(time.Now().Add(pongWait))
	})

	windowStart := time.Now()
	msgsInWindow := 0

	for {
		msgType, raw, err := c.conn.ReadMessage()
		if err != nil {
			break
		}
		if msgType != websocket.TextMessage {
			continue
		}

		now := time.Now()
		if now.Sub(windowStart) >= time.Second {
			windowStart = now
			msgsInWindow = 0
		}
		msgsInWindow++
		if msgsInWindow > maxMsgsPerSec {
			c.sendEnvelope(protocol.Envelope{
				Type:  protocol.TypeError,
				Error: "rate limit exceeded",
			})
			break
		}

		var env protocol.Envelope
		if err := json.Unmarshal(raw, &env); err != nil {
			c.sendEnvelope(protocol.Envelope{
				Type:  protocol.TypeError,
				Error: "invalid JSON frame",
			})
			continue
		}
		if !c.hub.handleEnvelope(c, env) {
			break
		}
	}
}

func (c *Client) writePump() {
	ticker := time.NewTicker(pingPeriod)
	defer func() {
		ticker.Stop()
		_ = c.conn.Close()
	}()

	for {
		select {
		case msg, ok := <-c.send:
			_ = c.conn.SetWriteDeadline(time.Now().Add(writeWait))
			if !ok {
				_ = c.conn.WriteMessage(websocket.CloseMessage, []byte{})
				return
			}
			if err := c.conn.WriteMessage(websocket.TextMessage, msg); err != nil {
				return
			}
		case <-ticker.C:
			_ = c.conn.SetWriteDeadline(time.Now().Add(writeWait))
			if err := c.conn.WriteMessage(websocket.PingMessage, nil); err != nil {
				return
			}
		}
	}
}

// Returns false if the connection should be terminated (e.g. brute-force limit reached).
func (h *Hub) handleEnvelope(c *Client, env protocol.Envelope) bool {
	switch env.Type {
	case protocol.TypeTimeSyncReq:
		recvMs := time.Now().UnixMilli()
		sendMs := time.Now().UnixMilli()
		c.sendEnvelope(protocol.Envelope{
			Type:         protocol.TypeTimeSyncRes,
			RequestID:    env.RequestID,
			ClientSendMs: env.ClientSendMs,
			ServerRecvMs: recvMs,
			ServerSendMs: sendMs,
			ServerTimeMs: sendMs,
		})

	case protocol.TypeCreateRoom:
		h.handleCreateRoom(c, env)

	case protocol.TypeJoinRoom:
		return h.handleJoinRoom(c, env)

	case protocol.TypeRejoinHost:
		return h.handleRejoinHost(c, env)

	case protocol.TypeLeaveRoom:
		h.handleLeaveRoom(c)

	case protocol.TypeCloseRoom:
		h.handleCloseRoom(c)

	case protocol.TypeKickMember:
		h.handleKickMember(c, env)

	case protocol.TypeAssignScenario:
		h.handleHostRoute(c, env, false)

	case protocol.TypeLiveCmd, protocol.TypeArmSync:
		h.handleHostRoute(c, env, true)

	case protocol.TypeStopAll:
		h.handleStopAll(c, env)

	case protocol.TypeConsentResponse:
		h.handleConsentResponse(c, env)

	case protocol.TypeTelemetry:
		h.handleTelemetry(c, env)

	default:
		c.sendEnvelope(protocol.Envelope{
			Type:      protocol.TypeError,
			RequestID: env.RequestID,
			Error:     "unknown message type",
		})
	}
	return true
}

func (h *Hub) handleCreateRoom(c *Client, env protocol.Envelope) {
	h.mu.Lock()
	if c.roomCode != "" {
		h.mu.Unlock()
		c.sendEnvelope(protocol.Envelope{Type: protocol.TypeError, RequestID: env.RequestID, Error: "already in a room"})
		return
	}
	if len(h.rooms) >= maxRooms {
		h.mu.Unlock()
		c.sendEnvelope(protocol.Envelope{Type: protocol.TypeError, RequestID: env.RequestID, Error: "room limit reached"})
		return
	}

	code, err := h.generateUniqueCodeLocked()
	if err != nil {
		h.mu.Unlock()
		c.sendEnvelope(protocol.Envelope{Type: protocol.TypeError, RequestID: env.RequestID, Error: "failed to generate room code"})
		return
	}

	token := randomHex(16)
	name := sanitizeDeviceName(env.DeviceName, "Host")

	c.token = token
	c.deviceName = name
	c.role = protocol.RoleHost
	c.roomCode = code

	room := &Room{
		code:           code,
		hostID:         c.id,
		hostToken:      token,
		hostDeviceName: name,
		host:           c,
		hostOnline:     true,
		members:        make(map[string]*Client, 8),
		lastActivity:   time.Now(),
	}
	h.rooms[code] = room
	roster := room.buildRosterLocked()
	clientID := c.id
	h.mu.Unlock()

	c.sendEnvelope(protocol.Envelope{
		Type:         protocol.TypeRoomCreated,
		RequestID:    env.RequestID,
		RoomCode:     code,
		ClientID:     clientID,
		Token:        token,
		Role:         protocol.RoleHost,
		ServerTimeMs: time.Now().UnixMilli(),
		Members:      roster,
	})
}

func (h *Hub) handleJoinRoom(c *Client, env protocol.Envelope) bool {
	code := strings.ToUpper(strings.TrimSpace(env.RoomCode))
	h.mu.Lock()
	if c.roomCode != "" {
		h.mu.Unlock()
		c.sendEnvelope(protocol.Envelope{Type: protocol.TypeError, RequestID: env.RequestID, Error: "already in a room"})
		return true
	}
	room, ok := h.rooms[code]
	if !ok {
		c.failedAuthCount++
		exceeded := c.failedAuthCount >= maxFailedAuthPerCon
		h.mu.Unlock()
		errMsg := "room not found"
		if exceeded {
			errMsg = "too many failed room attempts"
		}
		c.sendEnvelope(protocol.Envelope{Type: protocol.TypeError, RequestID: env.RequestID, Error: errMsg})
		return !exceeded
	}
	if len(room.members) >= maxMembersPerRoom {
		h.mu.Unlock()
		c.sendEnvelope(protocol.Envelope{Type: protocol.TypeError, RequestID: env.RequestID, Error: "room is full"})
		return true
	}

	token := randomHex(16)
	c.token = token
	c.deviceName = sanitizeDeviceName(env.DeviceName, "Member")
	c.role = protocol.RoleMember
	c.roomCode = code
	c.consentGranted = false
	if env.RootPowerAllowed != nil {
		c.rootPowerAllowed = *env.RootPowerAllowed
	}

	room.members[c.id] = c
	room.lastActivity = time.Now()
	roster := room.buildRosterLocked()
	recipients := room.allOnlineClientsLocked()
	clientID := c.id
	h.mu.Unlock()

	c.sendEnvelope(protocol.Envelope{
		Type:         protocol.TypeRoomJoined,
		RequestID:    env.RequestID,
		RoomCode:     code,
		ClientID:     clientID,
		Token:        token,
		Role:         protocol.RoleMember,
		ServerTimeMs: time.Now().UnixMilli(),
		Members:      roster,
	})
	broadcastRoomState(recipients, code, roster)
	return true
}

func (h *Hub) handleRejoinHost(c *Client, env protocol.Envelope) bool {
	code := strings.ToUpper(strings.TrimSpace(env.RoomCode))
	token := strings.TrimSpace(env.Token)

	h.mu.Lock()
	if c.roomCode != "" {
		h.mu.Unlock()
		c.sendEnvelope(protocol.Envelope{Type: protocol.TypeError, RequestID: env.RequestID, Error: "already in a room"})
		return true
	}
	room, ok := h.rooms[code]
	if !ok || !tokensEqual(room.hostToken, token) {
		c.failedAuthCount++
		exceeded := c.failedAuthCount >= maxFailedAuthPerCon
		h.mu.Unlock()
		c.sendEnvelope(protocol.Envelope{Type: protocol.TypeError, RequestID: env.RequestID, Error: "cannot rejoin room"})
		return !exceeded
	}

	oldHost := room.host
	if oldHost != nil && oldHost != c {
		oldHost.roomCode = ""
		oldHost.role = ""
	}

	c.id = room.hostID
	c.token = token
	c.deviceName = sanitizeDeviceName(env.DeviceName, room.hostDeviceName)
	c.role = protocol.RoleHost
	c.roomCode = code

	room.host = c
	room.hostOnline = true
	room.hostDeviceName = c.deviceName
	room.lastActivity = time.Now()
	roster := room.buildRosterLocked()
	recipients := room.allOnlineClientsLocked()
	clientID := c.id
	h.mu.Unlock()

	if oldHost != nil && oldHost != c {
		oldHost.close()
	}

	c.sendEnvelope(protocol.Envelope{
		Type:         protocol.TypeRoomJoined,
		RequestID:    env.RequestID,
		RoomCode:     code,
		ClientID:     clientID,
		Token:        token,
		Role:         protocol.RoleHost,
		ServerTimeMs: time.Now().UnixMilli(),
		Members:      roster,
	})
	broadcastRoomState(recipients, code, roster)
	return true
}

func (h *Hub) handleLeaveRoom(c *Client) {
	h.mu.Lock()
	code := c.roomCode
	if code == "" {
		h.mu.Unlock()
		return
	}
	room, ok := h.rooms[code]
	if !ok {
		c.roomCode = ""
		h.mu.Unlock()
		return
	}

	if c.role == protocol.RoleHost && room.host == c {
		members := room.disconnectAllAndClearLocked()
		delete(h.rooms, code)
		h.mu.Unlock()

		notifyRoomClosed(members, code, "Host closed the room")
		h.mediaStore.DeleteRoom(code)
		return
	}

	delete(room.members, c.id)
	c.roomCode = ""
	c.role = ""
	c.consentGranted = false
	room.lastActivity = time.Now()
	roster := room.buildRosterLocked()
	recipients := room.allOnlineClientsLocked()
	h.mu.Unlock()

	broadcastRoomState(recipients, code, roster)
}

func (h *Hub) handleCloseRoom(c *Client) {
	h.mu.Lock()
	code := c.roomCode
	room, ok := h.rooms[code]
	if !ok || c.role != protocol.RoleHost || room.host != c {
		h.mu.Unlock()
		c.sendEnvelope(protocol.Envelope{Type: protocol.TypeError, Error: "only host can close room"})
		return
	}
	members := room.disconnectAllAndClearLocked()
	delete(h.rooms, code)
	h.mu.Unlock()

	notifyRoomClosed(members, code, "Host closed the room")
	h.mediaStore.DeleteRoom(code)
}

func (h *Hub) handleKickMember(c *Client, env protocol.Envelope) {
	h.mu.Lock()
	room, ok := h.rooms[c.roomCode]
	if !ok || c.role != protocol.RoleHost || room.host != c {
		h.mu.Unlock()
		c.sendEnvelope(protocol.Envelope{Type: protocol.TypeError, RequestID: env.RequestID, Error: "only host can kick members"})
		return
	}
	target, exists := room.members[env.TargetClientID]
	if !exists {
		h.mu.Unlock()
		return
	}
	delete(room.members, target.id)
	target.roomCode = ""
	target.role = ""
	target.consentGranted = false
	room.lastActivity = time.Now()
	roster := room.buildRosterLocked()
	recipients := room.allOnlineClientsLocked()
	code := room.code
	h.mu.Unlock()

	target.sendEnvelope(protocol.Envelope{
		Type:     protocol.TypeKicked,
		RoomCode: code,
		Message:  "Removed by Host",
	})
	broadcastRoomState(recipients, code, roster)
}

func (h *Hub) handleHostRoute(c *Client, env protocol.Envelope, requireConsent bool) {
	h.mu.Lock()
	room, ok := h.rooms[c.roomCode]
	if !ok || c.role != protocol.RoleHost || room.host != c {
		h.mu.Unlock()
		c.sendEnvelope(protocol.Envelope{Type: protocol.TypeError, RequestID: env.RequestID, Error: "host privileges required"})
		return
	}
	room.lastActivity = time.Now()

	var targets []*Client
	if env.TargetClientID == "" || env.TargetClientID == protocol.TargetAll {
		for _, m := range room.members {
			if !requireConsent || m.consentGranted {
				targets = append(targets, m)
			}
		}
	} else if m, found := room.members[env.TargetClientID]; found {
		if !requireConsent || m.consentGranted {
			targets = append(targets, m)
		}
	}
	code := room.code
	hostID := c.id
	h.mu.Unlock()

	outbound := protocol.Envelope{
		Type:         env.Type,
		RequestID:    env.RequestID,
		RoomCode:     code,
		ClientID:     hostID,
		ScenarioID:   env.ScenarioID,
		ExecuteAtMs:  env.ExecuteAtMs,
		ServerTimeMs: time.Now().UnixMilli(),
		Payload:      env.Payload,
	}

	for _, t := range targets {
		t.sendEnvelope(outbound)
	}

	c.sendEnvelope(protocol.Envelope{
		Type:      protocol.TypeAck,
		RequestID: env.RequestID,
		Message:   "delivered",
	})
}

func (h *Hub) handleStopAll(c *Client, env protocol.Envelope) {
	h.mu.Lock()
	room, ok := h.rooms[c.roomCode]
	if !ok || c.role != protocol.RoleHost || room.host != c {
		h.mu.Unlock()
		return
	}
	room.lastActivity = time.Now()
	var targets []*Client
	if env.TargetClientID == "" || env.TargetClientID == protocol.TargetAll {
		for _, m := range room.members {
			targets = append(targets, m)
		}
	} else if m, found := room.members[env.TargetClientID]; found {
		targets = append(targets, m)
	}
	code := room.code
	hostID := c.id
	h.mu.Unlock()

	stopMsg := protocol.Envelope{
		Type:         protocol.TypeStopAll,
		RequestID:    env.RequestID,
		RoomCode:     code,
		ClientID:     hostID,
		ServerTimeMs: time.Now().UnixMilli(),
	}
	for _, t := range targets {
		t.sendEnvelope(stopMsg)
	}
}

func (h *Hub) handleConsentResponse(c *Client, env protocol.Envelope) {
	h.mu.Lock()
	room, ok := h.rooms[c.roomCode]
	if !ok || c.role != protocol.RoleMember {
		h.mu.Unlock()
		return
	}
	accepted := env.Accepted != nil && *env.Accepted
	c.consentGranted = accepted
	if env.RootPowerAllowed != nil {
		c.rootPowerAllowed = *env.RootPowerAllowed
	}
	room.lastActivity = time.Now()
	host := room.host
	roster := room.buildRosterLocked()
	recipients := room.allOnlineClientsLocked()
	code := room.code
	clientID := c.id
	deviceName := c.deviceName
	rootAllowed := c.rootPowerAllowed
	h.mu.Unlock()

	if host != nil {
		host.sendEnvelope(protocol.Envelope{
			Type:             protocol.TypeConsentResponse,
			RoomCode:         code,
			ClientID:         clientID,
			DeviceName:       deviceName,
			ScenarioID:       env.ScenarioID,
			Accepted:         &accepted,
			RootPowerAllowed: &rootAllowed,
			Message:          env.Message,
		})
	}
	broadcastRoomState(recipients, code, roster)
}

func (h *Hub) handleTelemetry(c *Client, env protocol.Envelope) {
	h.mu.Lock()
	room, ok := h.rooms[c.roomCode]
	if !ok || c.role != protocol.RoleMember {
		h.mu.Unlock()
		return
	}
	if env.RootPowerAllowed != nil {
		c.rootPowerAllowed = *env.RootPowerAllowed
	}
	room.lastActivity = time.Now()
	host := room.host
	code := room.code
	clientID := c.id
	deviceName := c.deviceName
	h.mu.Unlock()

	if host != nil {
		host.sendEnvelope(protocol.Envelope{
			Type:         protocol.TypeTelemetry,
			RoomCode:     code,
			ClientID:     clientID,
			DeviceName:   deviceName,
			ServerTimeMs: time.Now().UnixMilli(),
			Payload:      env.Payload,
		})
	}
}

func (h *Hub) onDisconnect(c *Client) {
	h.mu.Lock()
	if h.totalClients > 0 {
		h.totalClients--
	}

	code := c.roomCode
	if code == "" {
		h.mu.Unlock()
		return
	}
	room, ok := h.rooms[code]
	if !ok {
		c.roomCode = ""
		h.mu.Unlock()
		return
	}

	if c.role == protocol.RoleHost && room.host == c {
		// Keep room alive for 30s so Host can reconnect on mobile network switch
		room.host = nil
		room.hostOnline = false
		room.hostDisconnectedAt = time.Now()
		roster := room.buildRosterLocked()
		recipients := room.allOnlineClientsLocked()
		h.mu.Unlock()

		broadcastRoomState(recipients, code, roster)
		return
	}

	if existing, exists := room.members[c.id]; exists && existing == c {
		delete(room.members, c.id)
		roster := room.buildRosterLocked()
		recipients := room.allOnlineClientsLocked()
		h.mu.Unlock()

		broadcastRoomState(recipients, code, roster)
		return
	}

	h.mu.Unlock()
}

func (h *Hub) SweepExpiredRooms() int {
	now := time.Now()
	type closedInfo struct {
		code    string
		clients []*Client
		reason  string
	}
	var toClose []closedInfo

	h.mu.Lock()
	for code, room := range h.rooms {
		if !room.hostOnline && now.Sub(room.hostDisconnectedAt) > hostGracePeriod {
			clients := room.disconnectAllAndClearLocked()
			delete(h.rooms, code)
			toClose = append(toClose, closedInfo{
				code:    code,
				clients: clients,
				reason:  "Host timed out",
			})
			continue
		}
		if now.Sub(room.lastActivity) > roomIdleTTL {
			clients := room.disconnectAllAndClearLocked()
			delete(h.rooms, code)
			toClose = append(toClose, closedInfo{
				code:    code,
				clients: clients,
				reason:  "Room expired due to inactivity",
			})
		}
	}
	h.mu.Unlock()

	for _, item := range toClose {
		notifyRoomClosed(item.clients, item.code, item.reason)
		h.mediaStore.DeleteRoom(item.code)
	}
	return len(toClose)
}

func (h *Hub) CloseAllRooms(reason string) {
	type closedInfo struct {
		code    string
		clients []*Client
	}
	var all []closedInfo

	h.mu.Lock()
	for code, room := range h.rooms {
		all = append(all, closedInfo{
			code:    code,
			clients: room.disconnectAllAndClearLocked(),
		})
		delete(h.rooms, code)
	}
	h.mu.Unlock()

	for _, item := range all {
		notifyRoomClosed(item.clients, item.code, reason)
		for _, cl := range item.clients {
			cl.close()
		}
		h.mediaStore.DeleteRoom(item.code)
	}
}

func (r *Room) buildRosterLocked() []protocol.MemberSummary {
	out := make([]protocol.MemberSummary, 0, len(r.members)+1)
	out = append(out, protocol.MemberSummary{
		ClientID:       r.hostID,
		DeviceName:     r.hostDeviceName,
		Role:           protocol.RoleHost,
		ConsentGranted: true,
		Online:         r.hostOnline,
	})
	for _, m := range r.members {
		out = append(out, protocol.MemberSummary{
			ClientID:         m.id,
			DeviceName:       m.deviceName,
			Role:             protocol.RoleMember,
			ConsentGranted:   m.consentGranted,
			RootPowerAllowed: m.rootPowerAllowed,
			Online:           true,
		})
	}
	return out
}

func (r *Room) allOnlineClientsLocked() []*Client {
	list := make([]*Client, 0, len(r.members)+1)
	if r.host != nil && r.hostOnline {
		list = append(list, r.host)
	}
	for _, m := range r.members {
		list = append(list, m)
	}
	return list
}

func (r *Room) disconnectAllAndClearLocked() []*Client {
	clients := r.allOnlineClientsLocked()
	if r.host != nil {
		r.host.roomCode = ""
		r.host.role = ""
		r.host = nil
	}
	r.hostOnline = false
	for id, m := range r.members {
		m.roomCode = ""
		m.role = ""
		m.consentGranted = false
		delete(r.members, id)
	}
	return clients
}

func broadcastRoomState(recipients []*Client, code string, roster []protocol.MemberSummary) {
	if len(recipients) == 0 {
		return
	}
	data, err := json.Marshal(protocol.Envelope{
		Type:         protocol.TypeRoomState,
		RoomCode:     code,
		ServerTimeMs: time.Now().UnixMilli(),
		Members:      roster,
	})
	if err != nil {
		return
	}
	for _, cl := range recipients {
		cl.sendBytes(data)
	}
}

func notifyRoomClosed(clients []*Client, code, reason string) {
	if len(clients) == 0 {
		return
	}
	data, err := json.Marshal(protocol.Envelope{
		Type:     protocol.TypeRoomClosed,
		RoomCode: code,
		Message:  reason,
	})
	if err != nil {
		return
	}
	for _, cl := range clients {
		cl.sendBytes(data)
	}
}

func (h *Hub) generateUniqueCodeLocked() (string, error) {
	alphabetLen := big.NewInt(int64(len(codeAlphabet)))
	for attempt := 0; attempt < 32; attempt++ {
		var sb strings.Builder
		sb.Grow(6)
		for i := 0; i < 6; i++ {
			n, err := rand.Int(rand.Reader, alphabetLen)
			if err != nil {
				return "", err
			}
			sb.WriteByte(codeAlphabet[n.Int64()])
		}
		code := sb.String()
		if _, exists := h.rooms[code]; !exists {
			return code, nil
		}
	}
	return "", errors.New("exhausted room code attempts")
}

func randomHex(numBytes int) string {
	b := make([]byte, numBytes)
	_, _ = rand.Read(b)
	return hex.EncodeToString(b)
}

func tokensEqual(a, b string) bool {
	if a == "" || b == "" || len(a) != len(b) {
		return false
	}
	return subtle.ConstantTimeCompare([]byte(a), []byte(b)) == 1
}

func sanitizeDeviceName(raw, fallback string) string {
	cleaned := strings.TrimSpace(raw)
	if cleaned == "" {
		return fallback
	}
	runes := []rune(cleaned)
	if len(runes) > 48 {
		cleaned = string(runes[:48])
	}
	return cleaned
}
