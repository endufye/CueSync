package main

import (
	"context"
	"crypto/tls"
	"encoding/json"
	"errors"
	"flag"
	"io"
	"log"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"strconv"
	"strings"
	"syscall"
	"time"

	"cuesync-relay/internal/hub"
	"cuesync-relay/internal/media"
	"cuesync-relay/internal/ratelimit"

	"golang.org/x/crypto/acme/autocert"
)

const version = "0.5.0-relay"

func envStr(key, fallback string) string {
	if v := strings.TrimSpace(os.Getenv(key)); v != "" {
		return v
	}
	return fallback
}

func envInt64(key string, fallback int64) int64 {
	if v := strings.TrimSpace(os.Getenv(key)); v != "" {
		if n, err := strconv.ParseInt(v, 10, 64); err == nil {
			return n
		}
	}
	return fallback
}

func envBool(key string, fallback bool) bool {
	if v := strings.TrimSpace(os.Getenv(key)); v != "" {
		if b, err := strconv.ParseBool(v); err == nil {
			return b
		}
	}
	return fallback
}

func main() {
	addr := flag.String("addr", envStr("RELAY_ADDR", ":8443"), "HTTPS/WSS listen address")
	domain := flag.String("domain", envStr("RELAY_DOMAIN", ""), "Domain for automatic Let's Encrypt TLS (e.g. app.ficha.website)")
	acmeAddr := flag.String("acme-addr", envStr("RELAY_ACME_ADDR", ":80"), "HTTP-01 challenge listen address for Let's Encrypt")
	certDir := flag.String("cert-dir", envStr("RELAY_CERT_DIR", "/var/lib/cuesync-relay/certs"), "Directory to cache Let's Encrypt certificates")
	tlsCert := flag.String("tls-cert", envStr("RELAY_TLS_CERT", ""), "Optional manual TLS certificate file")
	tlsKey := flag.String("tls-key", envStr("RELAY_TLS_KEY", ""), "Optional manual TLS private key file")
	insecureHTTP := flag.Bool("insecure-http", envBool("RELAY_INSECURE_HTTP", false), "Allow plain HTTP/WS (local dev only)")
	cacheDir := flag.String("cache-dir", envStr("RELAY_CACHE_DIR", "/var/lib/cuesync-relay/cache"), "Temporary media cache directory")
	maxFileBytes := flag.Int64("max-file-bytes", envInt64("RELAY_MAX_FILE_BYTES", 1_572_864), "Max single media file size in bytes (1.5 MiB)")
	maxCacheMB := flag.Int64("max-cache-mb", envInt64("RELAY_MAX_CACHE_MB", 120), "Max total disk cache in MB")
	mediaTTLSec := flag.Int64("media-ttl-sec", envInt64("RELAY_MEDIA_TTL_SEC", 300), "Media file TTL in seconds (default 5 min)")
	trustProxy := flag.Bool("trust-proxy", envBool("RELAY_TRUST_PROXY", false), "Trust X-Forwarded-For header")
	flag.Parse()

	log.SetFlags(log.LstdFlags | log.LUTC)

	mediaStore, err := media.NewStore(
		*cacheDir,
		*maxFileBytes,
		(*maxCacheMB)*1024*1024,
		time.Duration(*mediaTTLSec)*time.Second,
	)
	if err != nil {
		log.Fatalf("failed to init media store: %v", err)
	}
	defer mediaStore.WipeAll()

	roomHub := hub.New(mediaStore)
	wsLimiter := ratelimit.New(3, 10, 2048)
	mediaLimiter := ratelimit.New(2, 8, 2048)

	mux := http.NewServeMux()

	// Lightweight health endpoint (no sensitive data)
	mux.HandleFunc("/healthz", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodGet && r.Method != http.MethodHead {
			http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
			return
		}
		rooms, clients := roomHub.Stats()
		files, bytesUsed := mediaStore.Stats()
		w.Header().Set("Content-Type", "application/json")
		w.Header().Set("Cache-Control", "no-store")
		_ = json.NewEncoder(w).Encode(map[string]any{
			"status":       "ok",
			"version":      version,
			"serverTimeMs": time.Now().UnixMilli(),
			"rooms":        rooms,
			"clients":      clients,
			"mediaFiles":   files,
			"mediaBytes":   bytesUsed,
		})
	})

	// WebSocket endpoint for room signaling, NTP sync, Live Director & Armed Sync
	mux.HandleFunc("/ws", func(w http.ResponseWriter, r *http.Request) {
		ip := ratelimit.ExtractClientIP(r, *trustProxy)
		if !wsLimiter.Allow(ip) {
			http.Error(w, "rate limit exceeded", http.StatusTooManyRequests)
			return
		}
		roomHub.ServeWS(w, r)
	})

	// Streaming media upload (Host-only, capped at 1.5 MiB, zero RAM buffering)
	mux.HandleFunc("/media/upload", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPost {
			http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
			return
		}
		ip := ratelimit.ExtractClientIP(r, *trustProxy)
		if !mediaLimiter.Allow(ip) {
			http.Error(w, "rate limit exceeded", http.StatusTooManyRequests)
			return
		}

		roomCode := strings.ToUpper(strings.TrimSpace(r.Header.Get("X-Room-Code")))
		token := strings.TrimSpace(r.Header.Get("X-Client-Token"))
		if !roomHub.AuthorizeHost(roomCode, token) {
			http.Error(w, "forbidden", http.StatusForbidden)
			return
		}

		if r.ContentLength > *maxFileBytes {
			http.Error(w, "file too large", http.StatusRequestEntityTooLarge)
			return
		}

		origName := r.Header.Get("X-File-Name")
		ext := filepath.Ext(origName)
		contentType := r.Header.Get("Content-Type")

		r.Body = http.MaxBytesReader(w, r.Body, *maxFileBytes+1024)
		defer r.Body.Close()

		entry, err := mediaStore.SaveStream(roomCode, ext, contentType, r.Body)
		if err != nil {
			switch {
			case errors.Is(err, media.ErrTooLarge):
				http.Error(w, "file exceeds 1.5 MB limit", http.StatusRequestEntityTooLarge)
			case errors.Is(err, media.ErrEmptyFile), errors.Is(err, media.ErrInvalidID):
				http.Error(w, err.Error(), http.StatusBadRequest)
			case errors.Is(err, media.ErrQuotaExceeded):
				http.Error(w, "server cache full", http.StatusInsufficientStorage)
			default:
				http.Error(w, "upload failed", http.StatusInternalServerError)
			}
			return
		}

		w.Header().Set("Content-Type", "application/json")
		w.Header().Set("Cache-Control", "no-store")
		_ = json.NewEncoder(w).Encode(map[string]any{
			"mediaId":     entry.MediaID,
			"size":        entry.Size,
			"expiresAtMs": entry.ExpiresAt.UnixMilli(),
		})
	})

	// Streaming media download (room members & host only, zero RAM buffering)
	mux.HandleFunc("/media/download/", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodGet {
			http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
			return
		}
		ip := ratelimit.ExtractClientIP(r, *trustProxy)
		if !mediaLimiter.Allow(ip) {
			http.Error(w, "rate limit exceeded", http.StatusTooManyRequests)
			return
		}

		trimmed := strings.TrimPrefix(r.URL.Path, "/media/download/")
		parts := strings.Split(trimmed, "/")
		if len(parts) != 2 {
			http.Error(w, "invalid path", http.StatusBadRequest)
			return
		}
		roomCode := strings.ToUpper(strings.TrimSpace(parts[0]))
		mediaID := strings.TrimSpace(parts[1])
		token := strings.TrimSpace(r.Header.Get("X-Client-Token"))

		if !roomHub.AuthorizeParticipant(roomCode, token) {
			http.Error(w, "forbidden", http.StatusForbidden)
			return
		}

		entry, file, err := mediaStore.OpenForRead(roomCode, mediaID)
		if err != nil {
			http.Error(w, "not found", http.StatusNotFound)
			return
		}
		defer file.Close()

		w.Header().Set("Content-Type", entry.ContentType)
		w.Header().Set("Content-Length", strconv.FormatInt(entry.Size, 10))
		w.Header().Set("Cache-Control", "no-store")
		_, _ = io.Copy(w, file)
	})

	// Background janitor (30s interval)
	stopJanitor := make(chan struct{})
	go func() {
		ticker := time.NewTicker(30 * time.Second)
		defer ticker.Stop()
		for {
			select {
			case <-ticker.C:
				mediaStore.PurgeExpired()
				roomHub.SweepExpiredRooms()
				wsLimiter.Prune(5 * time.Minute)
				mediaLimiter.Prune(5 * time.Minute)
			case <-stopJanitor:
				return
			}
		}
	}()

	srv := &http.Server{
		Addr:              *addr,
		Handler:           mux,
		ReadHeaderTimeout: 10 * time.Second,
		IdleTimeout:       60 * time.Second,
	}

	var acmeServer *http.Server

	go func() {
		switch {
		case *tlsCert != "" && *tlsKey != "":
			srv.TLSConfig = &tls.Config{MinVersion: tls.VersionTLS12}
			log.Printf("CueSync Relay %s starting with manual TLS on %s", version, *addr)
			if err := srv.ListenAndServeTLS(*tlsCert, *tlsKey); err != nil && !errors.Is(err, http.ErrServerClosed) {
				log.Fatalf("TLS server error: %v", err)
			}

		case *domain != "":
			if err := os.MkdirAll(*certDir, 0o700); err != nil {
				log.Fatalf("failed to create cert dir: %v", err)
			}
			certManager := &autocert.Manager{
				Prompt:     autocert.AcceptTOS,
				HostPolicy: autocert.HostWhitelist(*domain),
				Cache:      autocert.DirCache(*certDir),
			}
			tlsCfg := certManager.TLSConfig()
			tlsCfg.MinVersion = tls.VersionTLS12
			srv.TLSConfig = tlsCfg

			// Minimal HTTP-01 listener on :80 strictly for Let's Encrypt certificate renewal
			acmeServer = &http.Server{
				Addr:              *acmeAddr,
				Handler:           certManager.HTTPHandler(http.NotFoundHandler()),
				ReadHeaderTimeout: 10 * time.Second,
				IdleTimeout:       30 * time.Second,
			}
			go func() {
				log.Printf("ACME HTTP-01 challenge listener on %s for %s", *acmeAddr, *domain)
				if err := acmeServer.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
					log.Printf("ACME listener stopped: %v", err)
				}
			}()

			log.Printf("CueSync Relay %s starting with Auto-TLS (%s) on %s", version, *domain, *addr)
			if err := srv.ListenAndServeTLS("", ""); err != nil && !errors.Is(err, http.ErrServerClosed) {
				log.Fatalf("Auto-TLS server error: %v", err)
			}

		case *insecureHTTP:
			log.Printf("CueSync Relay %s starting in INSECURE HTTP mode on %s (dev only)", version, *addr)
			if err := srv.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
				log.Fatalf("HTTP server error: %v", err)
			}

		default:
			log.Fatalf("TLS required: provide --domain <host>, --tls-cert/--tls-key, or --insecure-http for local dev")
		}
	}()

	sigCh := make(chan os.Signal, 1)
	signal.Notify(sigCh, syscall.SIGINT, syscall.SIGTERM)
	<-sigCh

	log.Printf("Shutting down CueSync Relay...")
	close(stopJanitor)
	roomHub.CloseAllRooms("Server restarting")

	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	_ = srv.Shutdown(ctx)
	if acmeServer != nil {
		_ = acmeServer.Shutdown(ctx)
	}
	mediaStore.WipeAll()
	log.Printf("CueSync Relay stopped cleanly.")
}
