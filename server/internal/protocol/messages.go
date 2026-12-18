package protocol

import "encoding/json"

const (
	// Client -> Server
	TypeCreateRoom      = "CREATE_ROOM"
	TypeJoinRoom        = "JOIN_ROOM"
	TypeRejoinHost      = "REJOIN_HOST"
	TypeLeaveRoom       = "LEAVE_ROOM"
	TypeCloseRoom       = "CLOSE_ROOM"
	TypeKickMember      = "KICK_MEMBER"
	TypeTimeSyncReq     = "TIME_SYNC_REQ"
	TypeAssignScenario  = "ASSIGN_SCENARIO"
	TypeConsentResponse = "CONSENT_RESPONSE"
	TypeLiveCmd         = "LIVE_CMD"
	TypeArmSync         = "ARM_SYNC"
	TypeStopAll         = "STOP_ALL"
	TypeTelemetry       = "TELEMETRY"

	// Server -> Client
	TypeRoomCreated = "ROOM_CREATED"
	TypeRoomJoined  = "ROOM_JOINED"
	TypeRoomState   = "ROOM_STATE"
	TypeRoomClosed  = "ROOM_CLOSED"
	TypeKicked      = "KICKED"
	TypeTimeSyncRes = "TIME_SYNC_RES"
	TypeAck         = "ACK"
	TypeError       = "ERROR"

	RoleHost   = "host"
	RoleMember = "member"

	TargetAll = "ALL"
)

type MemberSummary struct {
	ClientID         string `json:"clientId"`
	DeviceName       string `json:"deviceName"`
	Role             string `json:"role"`
	ConsentGranted   bool   `json:"consentGranted"`
	RootPowerAllowed bool   `json:"rootPowerAllowed"`
	Online           bool   `json:"online"`
}

type Envelope struct {
	Type           string          `json:"type"`
	RequestID      string          `json:"requestId,omitempty"`
	RoomCode       string          `json:"roomCode,omitempty"`
	ClientID       string          `json:"clientId,omitempty"`
	TargetClientID string          `json:"targetClientId,omitempty"`
	Token          string          `json:"token,omitempty"`
	DeviceName     string          `json:"deviceName,omitempty"`
	Role           string          `json:"role,omitempty"`

	// NTP-like clock sync (all timestamps in Unix milliseconds)
	ServerTimeMs int64 `json:"serverTimeMs,omitempty"`
	ClientSendMs int64 `json:"clientSendMs,omitempty"`
	ServerRecvMs int64 `json:"serverRecvMs,omitempty"`
	ServerSendMs int64 `json:"serverSendMs,omitempty"`

	// Synchronized Armed Sync target UTC epoch ms (server clock)
	ExecuteAtMs int64 `json:"executeAtMs,omitempty"`

	// Consent / status fields
	Accepted         *bool  `json:"accepted,omitempty"`
	ConsentGranted   *bool  `json:"consentGranted,omitempty"`
	RootPowerAllowed *bool  `json:"rootPowerAllowed,omitempty"`
	ScenarioID       string `json:"scenarioId,omitempty"`

	// Opaque JSON payload (CueScenario / CueAction / DeviceTelemetry)
	Payload json.RawMessage `json:"payload,omitempty"`

	// Room roster and diagnostics
	Members []MemberSummary `json:"members,omitempty"`
	Message string          `json:"message,omitempty"`
	Error   string          `json:"error,omitempty"`
}
