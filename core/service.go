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
}

type session struct {
	id      string
	conn    *websocket.Conn
	active  bool
	out     chan []byte
	media   bool
	ticket  string
	expires time.Time
	video   *websocket.Conn
	frames  chan []byte
	ctx     context.Context
	cancel  context.CancelFunc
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
	return &Service{ctx: ctx, cancel: cancel, cfg: c, token: invite, cb: cb}, nil
}
func (s *Service) Start() { s.once.Do(func() { go s.serve() }) }
func (s *Service) Stop() {
	s.cancel()
	s.mu.Lock()
	defer s.mu.Unlock()
	if p := s.current; p != nil {
		p.cancel()
		p.conn.Close()
		if p.video != nil {
			p.video.Close()
		}
		s.current = nil
	}
}
func (s *Service) serve() {
	delay := time.Second
	for s.ctx.Err() == nil {
		ln, e := remote(s.ctx, s.cfg, s.cfg.TunnelID)
		if e == nil {
			delay = time.Second
			srv := httpServer(s.mainHandler())
			done := context.AfterFunc(s.ctx, func() { srv.Close(); ln.Close() })
			s.cb.Event("ready", "", "")
			srv.Serve(ln)
			srv.Close()
			done()
			s.mu.Lock()
			busy := s.current != nil
			s.mu.Unlock()
			if busy {
				s.Stop()
				s.cb.Event("offline", "", "")
				return
			}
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
func (s *Service) upgrade(w http.ResponseWriter, r *http.Request) (*websocket.Conn, string) {
	u := websocket.Upgrader{CheckOrigin: func(r *http.Request) bool { return r.Header.Get("Origin") == s.cfg.Origin }}
	c, e := u.Upgrade(w, r, nil)
	if e != nil {
		return nil, ""
	}
	c.SetReadLimit(1024)
	c.SetReadDeadline(time.Now().Add(5 * time.Second))
	var auth struct{ Token string }
	if c.ReadJSON(&auth) != nil {
		c.Close()
		return nil, ""
	}
	return c, auth.Token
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
	c, t := s.upgrade(w, r)
	if c == nil {
		return
	}
	defer c.Close()
	if subtle.ConstantTimeCompare([]byte(t), []byte(s.token)) != 1 {
		reject(c, "邀请链接无效")
		return
	}
	s.mu.Lock()
	if s.current != nil || s.ctx.Err() != nil {
		s.mu.Unlock()
		reject(c, "设备忙碌")
		return
	}
	ctx, cancel := context.WithCancel(s.ctx)
	p := &session{id: secret(), conn: c, out: make(chan []byte, 64), ctx: ctx, cancel: cancel}
	s.current = p
	s.mu.Unlock()
	defer func() {
		cancel()
		s.mu.Lock()
		active := p.active
		if s.current == p {
			s.current = nil
			if active {
				s.cancel()
			}
		}
		s.mu.Unlock()
		s.cb.Event("closed", p.id, "")
	}()
	c.SetReadLimit(65536)
	refresh := func(string) error { return c.SetReadDeadline(time.Now().Add(35 * time.Second)) }
	refresh("")
	c.SetPongHandler(refresh)
	go writer(p)
	s.SendSignal(p.id, `{"type":"waiting"}`)
	s.cb.Event("request", p.id, "")
	timeout := time.AfterFunc(90*time.Second, func() { s.Reject(p.id) })
	defer timeout.Stop()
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
		ok := s.current == p && p.active && ctx.Err() == nil
		s.mu.Unlock()
		if !ok {
			continue
		}
		switch m.Type {
		case "answer", "candidate", "quality-mode", "control-permission-request", "control", "keyframe", "jpeg":
			s.cb.Event("signal", p.id, string(data))
		case "relay":
			s.startRelay(p)
		case "ping":
			s.SendSignal(p.id, strings.Replace(string(data), `"ping"`, `"pong"`, 1))
		}
	}
}
func writer(p *session) {
	tick := time.NewTicker(12 * time.Second)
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
	p.active = true
	b, _ := json.Marshal(map[string]any{"type": "config", "iceServers": []any{map[string]any{"urls": s.cfg.Stun}}})
	p.out <- b
	return true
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
	if p := s.current; p != nil && p.id == id {
		select {
		case p.out <- []byte(body):
		default:
			p.cancel()
		}
	}
}
