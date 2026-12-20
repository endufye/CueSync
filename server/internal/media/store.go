package media

import (
	"crypto/rand"
	"encoding/hex"
	"errors"
	"io"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"
)

const maxConcurrentUploads = 8

var (
	ErrTooLarge      = errors.New("media file exceeds max allowed size")
	ErrEmptyFile     = errors.New("media file is empty")
	ErrNotFound      = errors.New("media file not found or expired")
	ErrInvalidID     = errors.New("invalid room or media identifier")
	ErrQuotaExceeded = errors.New("media cache quota exceeded")
)

type Entry struct {
	RoomCode    string
	MediaID     string
	ContentType string
	Size        int64
	FilePath    string
	CreatedAt   time.Time
	ExpiresAt   time.Time
}

type Store struct {
	mu            sync.Mutex
	uploadSem     chan struct{}
	baseDir       string
	maxFileBytes  int64
	maxTotalBytes int64
	ttl           time.Duration
	totalBytes    int64
	entries       map[string]*Entry // key: roomCode + "/" + mediaID
}

func NewStore(baseDir string, maxFileBytes, maxTotalBytes int64, ttl time.Duration) (*Store, error) {
	if err := os.MkdirAll(baseDir, 0o700); err != nil {
		return nil, err
	}
	s := &Store{
		uploadSem:     make(chan struct{}, maxConcurrentUploads),
		baseDir:       baseDir,
		maxFileBytes:  maxFileBytes,
		maxTotalBytes: maxTotalBytes,
		ttl:           ttl,
		entries:       make(map[string]*Entry),
	}
	// Clean any leftover temp files from a previous crash/restart
	s.WipeAll()
	return s, nil
}

func (s *Store) SaveStream(roomCode, rawExt, contentType string, r io.Reader) (*Entry, error) {
	if !isSafeRoomCode(roomCode) {
		return nil, ErrInvalidID
	}

	select {
	case s.uploadSem <- struct{}{}:
		defer func() { <-s.uploadSem }()
	case <-time.After(2 * time.Second):
		return nil, ErrQuotaExceeded
	}

	ext := sanitizeExt(rawExt)
	randBytes := make([]byte, 8)
	if _, err := rand.Read(randBytes); err != nil {
		return nil, err
	}
	mediaID := hex.EncodeToString(randBytes) + ext

	roomDir := filepath.Join(s.baseDir, roomCode)
	if err := os.MkdirAll(roomDir, 0o700); err != nil {
		return nil, err
	}

	tmpPath := filepath.Join(roomDir, mediaID+".part")
	finalPath := filepath.Join(roomDir, mediaID)

	f, err := os.OpenFile(tmpPath, os.O_CREATE|os.O_WRONLY|os.O_TRUNC, 0o600)
	if err != nil {
		return nil, err
	}

	// Stream directly to disk with hard cap (maxFileBytes + 1 to detect overflow)
	limited := io.LimitReader(r, s.maxFileBytes+1)
	written, copyErr := io.Copy(f, limited)
	closeErr := f.Close()

	if copyErr != nil {
		_ = os.Remove(tmpPath)
		return nil, copyErr
	}
	if closeErr != nil {
		_ = os.Remove(tmpPath)
		return nil, closeErr
	}
	if written == 0 {
		_ = os.Remove(tmpPath)
		return nil, ErrEmptyFile
	}
	if written > s.maxFileBytes {
		_ = os.Remove(tmpPath)
		return nil, ErrTooLarge
	}

	now := time.Now()
	if contentType == "" {
		contentType = "application/octet-stream"
	}

	s.mu.Lock()
	defer s.mu.Unlock()

	s.purgeExpiredLocked(now)
	if s.totalBytes+written > s.maxTotalBytes {
		s.evictOldestLocked(s.totalBytes + written - s.maxTotalBytes)
	}
	if s.totalBytes+written > s.maxTotalBytes {
		_ = os.Remove(tmpPath)
		return nil, ErrQuotaExceeded
	}

	if err := os.Rename(tmpPath, finalPath); err != nil {
		_ = os.Remove(tmpPath)
		return nil, err
	}

	entry := &Entry{
		RoomCode:    roomCode,
		MediaID:     mediaID,
		ContentType: contentType,
		Size:        written,
		FilePath:    finalPath,
		CreatedAt:   now,
		ExpiresAt:   now.Add(s.ttl),
	}
	s.entries[entryKey(roomCode, mediaID)] = entry
	s.totalBytes += written
	return entry, nil
}

func (s *Store) OpenForRead(roomCode, mediaID string) (*Entry, *os.File, error) {
	if !isSafeRoomCode(roomCode) || !isSafeMediaID(mediaID) {
		return nil, nil, ErrInvalidID
	}

	key := entryKey(roomCode, mediaID)
	now := time.Now()

	s.mu.Lock()
	entry, ok := s.entries[key]
	if !ok {
		s.mu.Unlock()
		return nil, nil, ErrNotFound
	}
	if now.After(entry.ExpiresAt) {
		s.deleteEntryLocked(key, entry)
		s.mu.Unlock()
		return nil, nil, ErrNotFound
	}
	copyEntry := *entry
	s.mu.Unlock()

	f, err := os.Open(copyEntry.FilePath)
	if err != nil {
		return nil, nil, ErrNotFound
	}
	return &copyEntry, f, nil
}

func (s *Store) DeleteRoom(roomCode string) {
	if !isSafeRoomCode(roomCode) {
		return
	}
	s.mu.Lock()
	for k, e := range s.entries {
		if e.RoomCode == roomCode {
			s.deleteEntryLocked(k, e)
		}
	}
	s.mu.Unlock()

	_ = os.RemoveAll(filepath.Join(s.baseDir, roomCode))
}

func (s *Store) PurgeExpired() int {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.purgeExpiredLocked(time.Now())
}

func (s *Store) Stats() (files int, totalBytes int64) {
	s.mu.Lock()
	defer s.mu.Unlock()
	return len(s.entries), s.totalBytes
}

func (s *Store) WipeAll() {
	s.mu.Lock()
	s.entries = make(map[string]*Entry)
	s.totalBytes = 0
	s.mu.Unlock()

	items, err := os.ReadDir(s.baseDir)
	if err != nil {
		return
	}
	for _, item := range items {
		_ = os.RemoveAll(filepath.Join(s.baseDir, item.Name()))
	}
}

func (s *Store) purgeExpiredLocked(now time.Time) int {
	removed := 0
	for k, e := range s.entries {
		if now.After(e.ExpiresAt) {
			s.deleteEntryLocked(k, e)
			removed++
		}
	}
	return removed
}

func (s *Store) evictOldestLocked(needBytes int64) {
	if needBytes <= 0 || len(s.entries) == 0 {
		return
	}
	list := make([]*Entry, 0, len(s.entries))
	for _, e := range s.entries {
		list = append(list, e)
	}
	sort.Slice(list, func(i, j int) bool {
		return list[i].CreatedAt.Before(list[j].CreatedAt)
	})
	var freed int64
	for _, e := range list {
		if freed >= needBytes {
			break
		}
		freed += e.Size
		s.deleteEntryLocked(entryKey(e.RoomCode, e.MediaID), e)
	}
}

func (s *Store) deleteEntryLocked(key string, e *Entry) {
	delete(s.entries, key)
	s.totalBytes -= e.Size
	if s.totalBytes < 0 {
		s.totalBytes = 0
	}
	_ = os.Remove(e.FilePath)
	// Remove parent room dir only if it became empty
	dir := filepath.Dir(e.FilePath)
	if dir != s.baseDir {
		_ = os.Remove(dir)
	}
}

func entryKey(roomCode, mediaID string) string {
	return roomCode + "/" + mediaID
}

func isSafeRoomCode(code string) bool {
	if len(code) != 6 {
		return false
	}
	for i := 0; i < len(code); i++ {
		c := code[i]
		if !((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) {
			return false
		}
	}
	return true
}

func isSafeMediaID(id string) bool {
	if len(id) < 4 || len(id) > 64 || strings.Contains(id, "..") {
		return false
	}
	for i := 0; i < len(id); i++ {
		c := id[i]
		ok := (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-'
		if !ok {
			return false
		}
	}
	return true
}

func sanitizeExt(raw string) string {
	raw = strings.ToLower(strings.TrimSpace(raw))
	raw = strings.TrimPrefix(raw, ".")
	if raw == "" || len(raw) > 6 {
		return ".bin"
	}
	for i := 0; i < len(raw); i++ {
		c := raw[i]
		if !((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
			return ".bin"
		}
	}
	return "." + raw
}
