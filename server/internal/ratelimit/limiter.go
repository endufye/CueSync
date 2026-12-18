package ratelimit

import (
	"net"
	"net/http"
	"strings"
	"sync"
	"time"
)

type bucket struct {
	tokens   float64
	lastSeen time.Time
}

type Limiter struct {
	mu         sync.Mutex
	ratePerSec float64
	burst      float64
	maxEntries int
	buckets    map[string]*bucket
}

func New(ratePerSec float64, burst int, maxEntries int) *Limiter {
	if maxEntries <= 0 {
		maxEntries = 2048
	}
	return &Limiter{
		ratePerSec: ratePerSec,
		burst:      float64(burst),
		maxEntries: maxEntries,
		buckets:    make(map[string]*bucket, 64),
	}
}

func (l *Limiter) Allow(key string) bool {
	now := time.Now()
	l.mu.Lock()
	defer l.mu.Unlock()

	b, ok := l.buckets[key]
	if !ok {
		if len(l.buckets) >= l.maxEntries {
			l.pruneLocked(now, 2*time.Minute)
		}
		if len(l.buckets) >= l.maxEntries {
			// Hard cap reached under flood: evict one arbitrary stale entry
			for k := range l.buckets {
				delete(l.buckets, k)
				break
			}
		}
		b = &bucket{
			tokens:   l.burst - 1.0,
			lastSeen: now,
		}
		l.buckets[key] = b
		return true
	}

	elapsed := now.Sub(b.lastSeen).Seconds()
	b.lastSeen = now
	if elapsed > 0 {
		b.tokens += elapsed * l.ratePerSec
		if b.tokens > l.burst {
			b.tokens = l.burst
		}
	}

	if b.tokens < 1.0 {
		return false
	}
	b.tokens -= 1.0
	return true
}

func (l *Limiter) Prune(maxIdle time.Duration) {
	l.mu.Lock()
	defer l.mu.Unlock()
	l.pruneLocked(time.Now(), maxIdle)
}

func (l *Limiter) pruneLocked(now time.Time, maxIdle time.Duration) {
	for k, b := range l.buckets {
		if now.Sub(b.lastSeen) > maxIdle {
			delete(l.buckets, k)
		}
	}
}

func ExtractClientIP(r *http.Request, trustProxy bool) string {
	if trustProxy {
		if xff := strings.TrimSpace(r.Header.Get("X-Forwarded-For")); xff != "" {
			if idx := strings.IndexByte(xff, ','); idx > 0 {
				xff = strings.TrimSpace(xff[:idx])
			}
			if ip := net.ParseIP(xff); ip != nil {
				return ip.String()
			}
		}
	}
	host, _, err := net.SplitHostPort(strings.TrimSpace(r.RemoteAddr))
	if err == nil && host != "" {
		return host
	}
	return r.RemoteAddr
}
