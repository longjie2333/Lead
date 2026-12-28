package mobile

import (
	"context"
	"crypto/subtle"
	"encoding/json"
	"net/http"
	"time"

	"github.com/gorilla/websocket"
)

func (s *Service) startRelay(p *session) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if p.media != nil {
		// A tunnel can retain a half-open stream after the browser has lost it.
		// Only the authenticated main session can replace its own video channel.
		if p.video != nil {
			p.video.Close()
			p.video = nil
			p.frames = nil
		}
		go s.issue(p, p.media)
		return
	}
	ctx, cancel := context.WithCancel(p.ctx)
	p.media, p.stopMedia = ctx, cancel
	if s.cfg.Provider == "cloudflare" {
		// Both hostnames share the same registered connector.
		go s.issue(p, ctx)
		return
	}
	go func() {
		defer cancel()
		ln, e := remote(ctx, s.cfg, s.cfg.MediaID)
		if e == nil {
			srv := httpServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { s.stream(p, ctx, w, r) }))
			done := context.AfterFunc(ctx, func() { srv.Close(); ln.Close() })
			s.issue(p, ctx)
			srv.Serve(ln)
			done()
			srv.Close()
		}
		s.mu.Lock()
		failed := p.media == ctx && ctx.Err() == nil
		if failed {
			p.media, p.stopMedia = nil, nil
		}
		s.mu.Unlock()
		if failed {
			s.SendSignal(p.id, `{"type":"relay-error"}`)
		}
	}()
}
func (s *Service) stopRelay(p *session) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if p.stopMedia != nil {
		p.stopMedia()
		p.media, p.stopMedia = nil, nil
	}
	p.ticket = ""
	p.video, p.frames = nil, nil
}

func (s *Service) issue(p *session, ctx context.Context) {
	s.mu.Lock()
	if ctx.Err() != nil || p.media != ctx || s.current != p {
		s.mu.Unlock()
		return
	}
	p.ticket = secret()
	p.expires = time.Now().Add(20 * time.Second)
	b, _ := json.Marshal(map[string]string{"type": "relay-ready", "url": "wss://" + s.cfg.MediaOrigin[8:] + "/video", "ticket": p.ticket})
	s.mu.Unlock()
	s.SendSignal(p.id, string(b))
}
func (s *Service) stream(p *session, ctx context.Context, w http.ResponseWriter, r *http.Request) {
	if r.URL.Path != "/video" || "https://"+r.Host != s.cfg.MediaOrigin {
		http.NotFound(w, r)
		return
	}
	c, auth := s.upgrade(w, r)
	if c == nil {
		return
	}
	defer c.Close()
	s.mu.Lock()
	if s.current != p || p.media != ctx || ctx.Err() != nil || p.video != nil || time.Now().After(p.expires) || p.ticket == "" || subtle.ConstantTimeCompare([]byte(auth.Token), []byte(p.ticket)) != 1 {
		s.mu.Unlock()
		c.WriteControl(websocket.CloseMessage, websocket.FormatCloseMessage(4004, "expired"), time.Now().Add(time.Second))
		return
	}
	p.ticket = ""
	p.video = c
	frames := make(chan []byte, 2)
	p.frames = frames
	s.mu.Unlock()
	defer func() {
		s.mu.Lock()
		if p.video == c {
			p.frames = nil
			p.video = nil
		}
		s.mu.Unlock()
	}()
	done := context.AfterFunc(ctx, func() { c.Close() })
	defer done()
	c.SetReadDeadline(time.Now().Add(35 * time.Second))
	c.SetPongHandler(func(string) error { return c.SetReadDeadline(time.Now().Add(35 * time.Second)) })
	tick := time.NewTicker(12 * time.Second)
	defer tick.Stop()
	closed := make(chan struct{})
	go func() { defer close(closed); c.ReadMessage() }()
	s.cb.Event("media", p.id, "")
	for {
		select {
		case <-ctx.Done():
			return
		case <-tick.C:
			if c.WriteControl(websocket.PingMessage, nil, time.Now().Add(2*time.Second)) != nil {
				return
			}
		case <-closed:
			return
		case b := <-frames:
			c.SetWriteDeadline(time.Now().Add(2 * time.Second))
			if c.WriteMessage(websocket.BinaryMessage, b) != nil {
				return
			}
			p.recordVideoWrite(b)
		}
	}
}

type videoStats struct {
	Written, Bytes        int64
	KeyFrames, KeyBytes   int64
	JpegFrames, JpegBytes int64
	Replaced, Rejected    int64
}

func (p *session) recordVideoWrite(frame []byte) {
	p.statsMu.Lock()
	defer p.statsMu.Unlock()
	size := int64(len(frame))
	p.stats.Written++
	p.stats.Bytes += size
	if len(frame) < 2 {
		return
	}
	switch {
	case frame[0] == 1 && frame[1] == 1:
		p.stats.KeyFrames++
		p.stats.KeyBytes += size
	case frame[0] == 2:
		p.stats.JpegFrames++
		p.stats.JpegBytes += size
	}
}

// VideoStats reports completed WebSocket messages (including the Lead header)
// and queue losses for this viewer, across media channel reconnects.
func (s *Service) VideoStats(id string) string {
	s.mu.Lock()
	p := s.current
	s.mu.Unlock()
	if p == nil || p.id != id {
		return "{}"
	}
	p.statsMu.Lock()
	stats := p.stats
	p.statsMu.Unlock()
	b, _ := json.Marshal(stats)
	return string(b)
}

// PushVideoFrame copies JNI-owned memory before returning. False requests encoder resync.
func (s *Service) PushVideoFrame(id string, data []byte) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	p := s.current
	if p == nil || p.id != id || !p.active || p.frames == nil || p.ctx.Err() != nil {
		return false
	}
	// A JPEG or a fresh keyframe is independently decodable. Discard stale
	// queued frames on resync instead of repeatedly requesting more keyframes.
	if len(data) > 1 && (data[0] == 2 || (data[0] == 1 && data[1] == 1)) {
		for len(p.frames) > 0 {
			select {
			case <-p.frames:
				p.statsMu.Lock()
				p.stats.Replaced++
				p.statsMu.Unlock()
			default:
			}
		}
	} else if len(p.frames) == cap(p.frames) {
		p.statsMu.Lock()
		p.stats.Rejected++
		p.statsMu.Unlock()
		return false
	}
	p.frames <- append([]byte(nil), data...)
	return true
}
