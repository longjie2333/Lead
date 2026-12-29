package mobile

import (
	"context"
	"crypto/rand"
	"crypto/subtle"
	"embed"
	"encoding/base64"
	"encoding/json"
	"errors"
	"io/fs"
	"net/http"
	"strings"
	"sync"
	"time"

	"github.com/gorilla/websocket"
)

//go:embed public
var site embed.FS

// Events are delivered off the Android UI thread. The owner discards stale callbacks.
type Events interface{ Event(kind, id, body string) }

type Service struct {
	ctx      context.Context
	cancel   context.CancelFunc
	cfg      config
	token    string
	cb       Events
	mu       sync.Mutex
	current  *session
	once     sync.Once
	attempts []time.Time
	grace    time.Duration
	pongWait time.Duration
}

type session struct {
	id        string
	conn      *websocket.Conn
	active    bool
	resume    string
	timer     *time.Timer
	until     time.Time
	out       chan []byte
	media     context.Context
	stopMedia context.CancelFunc
	ticket    string
	expires   time.Time
	video     *websocket.Conn
	frames    chan []byte
	statsMu   sync.Mutex
	stats     videoStats
	ctx       context.Context
	cancel    context.CancelFunc
}

func secret() string {
	b := make([]byte, 32)
	rand.Read(b)
	return base64.RawURLEncoding.EncodeToString(b)
}
func NewService(raw, invite string, cb Events) (*Service, error) {
	c, e := parse(raw)
	if e != nil {
		return nil, e
	}
	if len(invite) != 43 || cb == nil {
		return nil, errors.New("invalid invite or callback")
	}
	ctx, cancel := context.WithCancel(context.Background())
	return &Service{
		ctx: ctx, cancel: cancel, cfg: c, token: invite, cb: cb,
		grace: 15 * time.Minute, pongWait: 35 * time.Second,
	}, nil
}
func (s *Service) Start() { s.once.Do(func() { go s.serve() }) }
func (s *Service) Stop() {
	s.mu.Lock()
	defer s.mu.Unlock()
	if p := s.current; p != nil {
		if p.timer != nil {
			p.timer.Stop()
		}
		p.conn.WriteControl(websocket.CloseMessage, websocket.FormatCloseMessage(4000, "ended"), time.Now().Add(250*time.Millisecond))
		p.cancel()
		p.conn.Close()
		if p.video != nil {
			p.video.Close()
		}
		s.current = nil
	}
	s.cancel()
}
func (s *Service) serve() {
	var origin *cfOrigin
	if s.cfg.Provider == "cloudflare" {
		origin = s.newCFOrigin()
		defer origin.Close()
	}
	delay := time.Second
	ready := func() {
		delay = time.Second
		s.cb.Event("ready", "", "")
	}
	for s.ctx.Err() == nil {
		if origin != nil {
			runCloudflare(s.ctx, s.cfg, origin, ready)
		} else if ln, e := remote(s.ctx, s.cfg, s.cfg.TunnelID); e == nil {
			srv := httpServer(s.mainHandler())
			done := context.AfterFunc(s.ctx, func() { srv.Close(); ln.Close() })
			ready()
			srv.Serve(ln)
			srv.Close()
			done()
		}
		if s.ctx.Err() != nil {
			return
		}
		s.cb.Event("retry", "", "")
		select {
		case <-s.ctx.Done():
			return
		case <-time.After(delay):
		}
		delay = min(15*time.Second, delay*2)
	}
}
func httpServer(h http.Handler) *http.Server {
	return &http.Server{Handler: h, ReadHeaderTimeout: 6 * time.Second, IdleTimeout: 30 * time.Second, MaxHeaderBytes: 16384}
}
func (s *Service) mainHandler() http.Handler {
	assets, _ := fs.Sub(site, "public")
	static := http.FileServer(http.FS(assets))
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Cache-Control", "no-store")
		w.Header().Set("Referrer-Policy", "no-referrer")
		w.Header().Set("Content-Security-Policy", "default-src 'self'; frame-ancestors 'none'; object-src 'none'; base-uri 'none'; img-src 'self' blob: data:; style-src 'self' 'unsafe-inline'; connect-src 'self' wss://"+s.cfg.Origin[8:]+" wss://"+s.cfg.MediaOrigin[8:])
		if "https://"+r.Host != s.cfg.Origin || r.Method != "GET" {
			http.NotFound(w, r)
			return
		}
		if r.URL.Path == "/ws" {
			s.signal(w, r)
			return
		}
		if r.URL.Path != "/" && strings.HasSuffix(r.URL.Path, "/") {
			http.NotFound(w, r)
			return
		}
		static.ServeHTTP(w, r)
	})
}

type handshake struct{ Token, Resume string }

func (s *Service) upgrade(w http.ResponseWriter, r *http.Request) (*websocket.Conn, handshake) {
	var auth handshake
	u := websocket.Upgrader{CheckOrigin: func(r *http.Request) bool { return r.Header.Get("Origin") == s.cfg.Origin }}
	c, e := u.Upgrade(w, r, nil)
	if e != nil {
		return nil, auth
	}
	c.SetReadLimit(1024)
	c.SetReadDeadline(time.Now().Add(5 * time.Second))
	if c.ReadJSON(&auth) != nil {
		c.Close()
		return nil, auth
	}
	return c, auth
}
func reject(c *websocket.Conn, msg string) {
	c.SetWriteDeadline(time.Now().Add(time.Second))
	c.WriteJSON(map[string]string{"type": "error", "message": msg})
}
func (s *Service) signal(w http.ResponseWriter, r *http.Request) {
	s.mu.Lock()
	now := time.Now()
	for len(s.attempts) > 0 && now.Sub(s.attempts[0]) > time.Minute {
		s.attempts = s.attempts[1:]
	}
	if len(s.attempts) >= 20 {
		s.mu.Unlock()
		http.Error(w, "busy", 429)
		return
	}
	s.attempts = append(s.attempts, now)
	s.mu.Unlock()
	c, auth := s.upgrade(w, r)
	if c == nil {
		return
	}
	defer c.Close()
	if subtle.ConstantTimeCompare([]byte(auth.Token), []byte(s.token)) != 1 {
		reject(c, "邀请链接无效")
		return
	}
	s.mu.Lock()
	prev := s.current
	if s.ctx.Err() != nil || (prev != nil && auth.Resume == "") {
		s.mu.Unlock()
		reject(c, "设备忙碌")
		return
	}
	if auth.Resume != "" {
		if prev == nil || !prev.active || subtle.ConstantTimeCompare([]byte(auth.Resume), []byte(prev.resume)) != 1 ||
			(prev.timer != nil && !time.Now().Before(prev.until)) {
			s.mu.Unlock()
			reject(c, "协助已结束")
			return
		}
		if prev.ctx.Err() == nil || prev.timer == nil {
			// The phone may still be waiting for the previous socket's pong.
			s.mu.Unlock()
			c.WriteControl(websocket.CloseMessage, websocket.FormatCloseMessage(4001, "retry"), time.Now().Add(time.Second))
			return
		}
		prev.timer.Stop()
	}
	ctx, cancel := context.WithCancel(s.ctx)
	p := &session{id: secret(), resume: auth.Resume, conn: c, out: make(chan []byte, 64), ctx: ctx, cancel: cancel}
	s.current = p
	if prev != nil {
		p.until = prev.until
		s.scheduleExpiry(p)
		s.activate(p)
	} else {
		p.resume = secret()
	}
	s.mu.Unlock()
	defer s.disconnect(p)
	c.SetReadLimit(65536)
	refresh := func(string) error { return c.SetReadDeadline(time.Now().Add(s.pongWait)) }
	refresh("")
	c.SetPongHandler(refresh)
	go writer(p, s.pongWait/3)
	if prev != nil {
		s.cb.Event("resumed", p.id, prev.id)
	} else {
		waiting, _ := json.Marshal(map[string]string{"type": "waiting", "resume": p.resume})
		s.SendSignal(p.id, string(waiting))
		s.cb.Event("request", p.id, "")
		timeout := time.AfterFunc(90*time.Second, func() { s.Reject(p.id) })
		defer timeout.Stop()
	}
	for {
		_, data, e := c.ReadMessage()
		if e != nil {
			return
		}
		var m struct{ Type string }
		if json.Unmarshal(data, &m) != nil {
			return
		}
		s.mu.Lock()
		ok := s.current == p && p.active && p.until.IsZero() && ctx.Err() == nil
		s.mu.Unlock()
		if !ok {
			continue
		}
		switch m.Type {
		case "answer", "candidate", "quality-mode", "control-permission-request", "control-context-request", "input-reset", "control", "keyframe", "jpeg", "relay-only", "direct-frames":
			s.cb.Event("signal", p.id, string(data))
		case "direct":
			s.stopRelay(p)
			s.cb.Event("signal", p.id, string(data))
		case "relay":
			s.startRelay(p)
		case "ping":
			s.SendSignal(p.id, strings.Replace(string(data), `"ping"`, `"pong"`, 1))
		}
	}
}

// Tear down every transport on loss. Only the approved session can be resumed.
func (s *Service) disconnect(p *session) {
	s.mu.Lock()
	if s.current != p || s.ctx.Err() != nil {
		s.mu.Unlock()
		return
	}
	p.cancel()
	if !p.active {
		s.current = nil
		s.mu.Unlock()
		s.cb.Event("closed", p.id, "")
		return
	}
	s.mu.Unlock()
	s.cb.Event("paused", p.id, "")
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.current != p || s.ctx.Err() != nil {
		return
	}
	if p.until.IsZero() {
		p.until = time.Now().Add(s.grace)
	}
	s.scheduleExpiry(p)
}

// Called with mu held. Candidate connections inherit the original outage budget.
func (s *Service) scheduleExpiry(p *session) {
	if p.timer != nil {
		p.timer.Stop()
	}
	deadline := p.until
	p.timer = time.AfterFunc(time.Until(deadline), func() {
		s.mu.Lock()
		if s.current != p || s.ctx.Err() != nil || !p.until.Equal(deadline) {
			s.mu.Unlock()
			return
		}
		s.current = nil
		s.cancel()
		s.mu.Unlock()
		s.cb.Event("closed", p.id, "")
	})
}

func writer(p *session, pingInterval time.Duration) {
	tick := time.NewTicker(pingInterval)
	defer tick.Stop()
	defer p.conn.Close()
	for {
		var b []byte
		kind := websocket.TextMessage
		select {
		case <-p.ctx.Done():
			return
		case b = <-p.out:
		case <-tick.C:
			kind = websocket.PingMessage
		}
		p.conn.SetWriteDeadline(time.Now().Add(5 * time.Second))
		if p.conn.WriteMessage(kind, b) != nil {
			return
		}
	}
}
func (s *Service) Approve(id string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	p := s.current
	if p == nil || p.id != id || p.ctx.Err() != nil || p.active {
		return false
	}
	s.activate(p)
	return true
}

// IceServers supplies the same validated configuration to Android and the browser.
func (s *Service) IceServers() string {
	if len(s.cfg.Stun) == 0 {
		return "[]"
	}
	b, _ := json.Marshal([]any{map[string]any{"urls": s.cfg.Stun}})
	return string(b)
}

func (s *Service) activate(p *session) {
	p.active = true
	b, _ := json.Marshal(map[string]any{"type": "config", "provider": s.cfg.Provider, "resume": p.resume, "iceServers": json.RawMessage(s.IceServers())})
	p.out <- b
}
func (s *Service) Reject(id string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if p := s.current; p != nil && p.id == id && !p.active {
		p.conn.WriteControl(websocket.CloseMessage, websocket.FormatCloseMessage(4003, "declined"), time.Now().Add(250*time.Millisecond))
		p.cancel()
		p.conn.Close()
	}
}
func (s *Service) SendSignal(id, body string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if p := s.current; p != nil && p.id == id && p.ctx.Err() == nil {
		var state struct {
			Type        string
			StateSynced bool
		}
		json.Unmarshal([]byte(body), &state)
		if !p.until.IsZero() && !time.Now().Before(p.until) {
			return
		}
		select {
		case p.out <- []byte(body):
			if state.Type == "stream-info" && state.StateSynced {
				if p.timer != nil {
					p.timer.Stop()
				}
				p.timer = nil
				p.until = time.Time{}
			}
		default:
			p.cancel()
		}
	}
}
