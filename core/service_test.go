package mobile

import (
	"context"
	"crypto/tls"
	"crypto/x509"
	"encoding/json"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"slices"
	"strings"
	"testing"
	"time"

	"github.com/gorilla/websocket"
)

type event struct{ kind, id string }
type events chan event

func (es events) Event(k, id, _ string) { es <- event{k, id} }
func (es events) wait(t *testing.T, k string) string {
	t.Helper()
	select {
	case e := <-es:
		if e.kind != k {
			t.Fatalf("got %s, want %s", e.kind, k)
		}
		return e.id
	case <-time.After(6 * time.Second):
		t.Fatal("timeout: " + k)
	}
	return ""
}
func fixture(t *testing.T) (*Service, events) {
	t.Helper()
	b, e := os.ReadFile("../deploy/lead.example.json")
	if e != nil {
		t.Fatal(e)
	}
	ch := make(events, 10)
	s, e := NewService(strings.ReplaceAll(string(b), "REPLACE_WITH_PRIVATE_PASSWORD", "loopback-integration-pass"), secret(), ch)
	if e != nil {
		t.Fatal(e)
	}
	t.Cleanup(s.Stop)
	return s, ch
}
func TestRejectEmptyRoute(t *testing.T) {
	if ValidateConfig("{}") == nil {
		t.Fatal("empty configuration accepted")
	}
}

func TestStunDefaults(t *testing.T) {
	data, err := os.ReadFile("../deploy/lead.example.json")
	if err != nil {
		t.Fatal(err)
	}
	var cfg config
	if err := json.Unmarshal(data, &cfg); err != nil {
		t.Fatal(err)
	}
	cfg.Password = secret()
	want := cfg.Stun
	domestic := []string{"stun:stun.hitv.com:3478", "stun:stun.miwifi.com:3478", "stun:stun.chat.bilibili.com:3478"}
	if len(want) != 5 || !slices.Equal(want[:3], domestic) {
		t.Fatalf("unexpected STUN template: %v", want)
	}
	custom := []string{"stun:private.example.com:3478", "stun:stun.cloudflare.com:3478"}
	for _, tc := range []struct{ input, expected []string }{
		{nil, want},
		{[]string{}, []string{}},
		{[]string{"stun:stun.cloudflare.com:3478"}, []string{"stun:stun.cloudflare.com:3478"}},
		{[]string{"stun:stun.cloudflare.com:3478", "stun:stun.l.google.com:19302"}, []string{"stun:stun.cloudflare.com:3478", "stun:stun.l.google.com:19302"}},
		{custom, custom},
	} {
		cfg.Stun = tc.input
		raw, err := json.Marshal(cfg)
		if err != nil {
			t.Fatal(err)
		}
		if tc.input == nil {
			var fields map[string]json.RawMessage
			json.Unmarshal(raw, &fields)
			delete(fields, "Stun")
			raw, _ = json.Marshal(fields)
		}
		parsed, err := parse(string(raw))
		if err != nil || !slices.Equal(parsed.Stun, tc.expected) {
			t.Fatalf("input %v: got %v, %v", tc.input, parsed.Stun, err)
		}
		if len(tc.expected) == 0 && (&Service{cfg: parsed}).IceServers() != "[]" {
			t.Fatal("disabled STUN produced an empty urls object")
		}
	}
}

func TestConfigPassword(t *testing.T) {
	b, err := os.ReadFile("../deploy/lead.example.json")
	if err != nil {
		t.Fatal(err)
	}
	for _, n := range []int{14, 15, 16, 255, 256} {
		raw := strings.Replace(string(b), "REPLACE_WITH_PRIVATE_PASSWORD", strings.Repeat("a", n), 1)
		err := ValidateConfig(raw)
		if n >= 16 && n <= 255 {
			if err != nil {
				t.Fatalf("%d bytes: %v", n, err)
			}
		} else if err == nil || !strings.Contains(err.Error(), "16–255") {
			t.Fatalf("%d bytes: expected password length error, got %v", n, err)
		}
	}
}

func TestStunSemanticsAcrossProviders(t *testing.T) {
	gost, _ := os.ReadFile("../deploy/lead.example.json")
	base := strings.ReplaceAll(string(gost), "REPLACE_WITH_PRIVATE_PASSWORD", "loopback-integration-pass")
	v2 := strings.Replace(base, `"version": 1`, `"version": 2, "provider": "gost"`, 1)
	for _, raw := range []string{base, v2, cfFixture(t)} {
		for _, input := range []string{"missing", "[]", `["stun:stun.cloudflare.com:3478"]`, "null"} {
			var fields map[string]json.RawMessage
			if err := json.Unmarshal([]byte(raw), &fields); err != nil {
				t.Fatal(err)
			}
			for key := range fields {
				if strings.EqualFold(key, "stun") {
					delete(fields, key)
				}
			}
			if input != "missing" {
				fields["stun"] = json.RawMessage(input)
			}
			encoded, _ := json.Marshal(fields)
			parsed, err := parse(string(encoded))
			if input == "null" {
				if err == nil {
					t.Fatal("null STUN list accepted")
				}
				continue
			}
			if err != nil {
				t.Fatal(err)
			}
			want := 1
			if input == "missing" {
				want = 5
			}
			if input == "[]" {
				want = 0
			}
			if len(parsed.Stun) != want {
				t.Fatalf("%s: %v", input, parsed.Stun)
			}
			fields["stun"], _ = json.Marshal(parsed.Stun)
			again, _ := json.Marshal(fields)
			second, err := parse(string(again))
			if err != nil || !slices.Equal(parsed.Stun, second.Stun) {
				t.Fatal("parse changed explicit list")
			}
		}
	}
}
func TestOrigin(t *testing.T) {
	s, _ := fixture(t)
	srv := httptest.NewServer(s.mainHandler())
	defer srv.Close()
	_, r, e := websocket.DefaultDialer.Dial("ws"+srv.URL[4:]+"/ws", http.Header{"Host": {"lead.example.com"}, "Origin": {"https://example.org"}})
	if e == nil || r == nil || r.StatusCode != 403 {
		t.Fatal("unexpected origin accepted")
	}
}
func signaling(t *testing.T, s *Service) func(string, string) *websocket.Conn {
	t.Helper()
	server := httptest.NewServer(s.mainHandler())
	t.Cleanup(server.Close)
	return func(token, resume string) *websocket.Conn {
		t.Helper()
		c, _, e := websocket.DefaultDialer.Dial("ws"+server.URL[4:]+"/ws", http.Header{"Host": {"lead.example.com"}, "Origin": {s.cfg.Origin}})
		if e != nil {
			t.Fatal(e)
		}
		t.Cleanup(func() { c.Close() })
		c.SetReadDeadline(time.Now().Add(3 * time.Second))
		c.WriteJSON(map[string]string{"token": token, "resume": resume})
		return c
	}
}

func TestSession(t *testing.T) {
	s, es := fixture(t)
	connect := signaling(t, s)
	expect(t, connect(secret(), ""), "error")
	a := connect(s.token, "")
	expect(t, a, "waiting")
	id := es.wait(t, "request")
	expect(t, connect(s.token, ""), "error")
	a.WriteJSON(map[string]string{"type": "control"})
	a.WriteJSON(map[string]string{"type": "direct-frames"})
	time.Sleep(50 * time.Millisecond)
	if len(es) != 0 {
		t.Fatal("premature control")
	}
	s.Reject(id)
	es.wait(t, "closed")
	b := connect(s.token, "")
	expect(t, b, "waiting")
	id2 := es.wait(t, "request")
	if s.Approve(id) || !s.Approve(id2) {
		t.Fatal("invalid approval")
	}
	expect(t, b, "config")
	if err := b.WriteJSON(map[string]string{"type": "direct-frames"}); err != nil {
		t.Fatal(err)
	}
	if es.wait(t, "signal") != id2 {
		t.Fatal("direct video request lost session ownership")
	}
	s.Stop()
	if _, _, e := b.ReadMessage(); !websocket.IsCloseError(e, 4000) {
		t.Fatal("session not revoked")
	}
}

func TestResume(t *testing.T) {
	s, es := fixture(t)
	if s.grace != 15*time.Minute {
		t.Fatal("unexpected reconnect interval")
	}
	s.grace = 500 * time.Millisecond
	connect := signaling(t, s)
	first := connect(s.token, "")
	key := expect(t, first, "waiting")["resume"].(string)
	id := es.wait(t, "request")
	expect(t, connect(s.token, key), "error")
	if !s.Approve(id) || expect(t, first, "config")["resume"] != key {
		t.Fatal("approval failed")
	}
	if _, _, err := connect(s.token, key).ReadMessage(); !websocket.IsCloseError(err, 4001) {
		t.Fatal("replaced live connection")
	}
	first.Close()
	es.wait(t, "paused")
	expect(t, connect(s.token, ""), "error")
	expect(t, connect(s.token, secret()), "error")
	expect(t, connect(secret(), key), "error")
	second := connect(s.token, key)
	expect(t, second, "config")
	newID := es.wait(t, "resumed")
	if newID == id {
		t.Fatal("reused transport id")
	}
	s.SendSignal(newID, `{"type":"stream-info","stateSynced":true}`)
	expect(t, second, "stream-info")
	s.SendSignal(id, `{"type":"stale"}`)
	second.WriteJSON(map[string]string{"type": "ping"})
	expect(t, second, "pong")
	second.Close()
	es.wait(t, "paused")
	if es.wait(t, "closed") != newID || s.ctx.Err() == nil {
		t.Fatal("reconnect timeout did not release session")
	}
	expect(t, connect(s.token, key), "error")
}
func expect(t *testing.T, c *websocket.Conn, kind string) map[string]any {
	t.Helper()
	var m map[string]any
	if e := c.ReadJSON(&m); e != nil || m["type"] != kind {
		t.Fatalf("want %s got %v %v", kind, m["type"], e)
	}
	return m
}

func TestResumeDeadlineRequiresPhoneSync(t *testing.T) {
	s, es := fixture(t)
	s.grace = 3 * time.Second
	connect := signaling(t, s)
	first := connect(s.token, "")
	key := expect(t, first, "waiting")["resume"].(string)
	id := es.wait(t, "request")
	s.Approve(id)
	expect(t, first, "config")
	first.Close()
	es.wait(t, "paused")
	until := func() time.Time {
		t.Helper()
		for deadline := time.Now().Add(time.Second); time.Now().Before(deadline); {
			s.mu.Lock()
			p := s.current
			ready := p != nil && p.timer != nil
			var value time.Time
			if ready {
				value = p.until
			}
			s.mu.Unlock()
			if ready {
				return value
			}
			time.Sleep(time.Millisecond)
		}
		t.Fatal("missing recovery deadline")
		return time.Time{}
	}
	original := until()
	second := connect(s.token, key)
	expect(t, second, "config")
	newID := es.wait(t, "resumed")
	if !until().Equal(original) {
		t.Fatal("config extended deadline")
	}
	if _, _, err := connect(s.token, key).ReadMessage(); !websocket.IsCloseError(err, 4001) {
		t.Fatal("replaced live recovery candidate")
	}
	second.Close()
	es.wait(t, "paused")
	if !until().Equal(original) {
		t.Fatal("partial recovery extended deadline")
	}
	third := connect(s.token, key)
	expect(t, third, "config")
	newID = es.wait(t, "resumed")
	s.SendSignal(newID, `{"type":"stream-info","stateSynced":true}`)
	expect(t, third, "stream-info")
	s.mu.Lock()
	committed := s.current.until.IsZero() && s.current.timer == nil
	s.mu.Unlock()
	if !committed {
		t.Fatal("phone synchronization did not commit recovery")
	}
}

func TestRelayResync(t *testing.T) {
	s, _ := fixture(t)
	frames := make(chan []byte, 2)
	s.current = &session{id: "viewer", active: true, ctx: s.ctx, frames: frames}
	defer func() { s.current = nil }()
	for _, kind := range []byte{1, 2} {
		for range cap(frames) {
			frames <- []byte{1, 0}
		}
		if s.PushVideoFrame("viewer", []byte{1, 0}) {
			t.Fatal("accepted delta from a broken prediction chain")
		}
		if !s.PushVideoFrame("viewer", []byte{kind, 1}) || len(frames) != 1 || (<-frames)[0] != kind {
			t.Fatal("queued video did not resync")
		}
	}
	checkVideoStats(t, s, "viewer", videoStats{Replaced: 4, Rejected: 2})
	if s.VideoStats("other") != "{}" {
		t.Fatal("wrong viewer received video stats")
	}
}

func checkVideoStats(t *testing.T, s *Service, id string, want videoStats) {
	t.Helper()
	// The receiver may finish reading just before the writer updates its counters.
	deadline := time.Now().Add(time.Second)
	for {
		var got videoStats
		raw := s.VideoStats(id)
		if err := json.Unmarshal([]byte(raw), &got); err != nil || raw == "{}" {
			t.Fatalf("missing video stats: %q", raw)
		}
		if got == want {
			return
		}
		if got.Written >= want.Written || time.Now().After(deadline) {
			t.Fatalf("video stats %+v, want %+v", got, want)
		}
		time.Sleep(time.Millisecond)
	}
}

// Optional local integration test using deploy/gost.example.yaml on loopback ports.
func TestGOST(t *testing.T) {
	path := os.Getenv("LEAD_TEST_CERT")
	if path == "" {
		t.Skip("no test GOST")
	}
	pem, e := os.ReadFile(path)
	if e != nil {
		t.Fatal(e)
	}
	pool := x509.NewCertPool()
	pool.AppendCertsFromPEM(pem)
	s, es := fixture(t)
	s.cfg.roots = pool
	// An abrupt disconnect can leave a half-open GOST stream until the heartbeat expires.
	s.pongWait = 2 * time.Second
	s.cfg.Server = "127.0.0.1:19444"
	q, e := bind(s.ctx, s.cfg, s.cfg.MediaID, true)
	if e != nil {
		t.Fatal(e)
	}
	q.Close()
	s.Start()
	es.wait(t, "ready")
	dial := func(ctx context.Context, network, addr string) (net.Conn, error) {
		return (&net.Dialer{}).DialContext(ctx, "tcp", "127.0.0.1:19443")
	}
	tc := &tls.Config{RootCAs: pool}
	client := http.Client{Transport: &http.Transport{DialContext: dial, TLSClientConfig: tc}, Timeout: 5 * time.Second}
	resp, e := client.Get(s.cfg.Origin)
	if e != nil {
		t.Fatal(e)
	}
	resp.Body.Close()
	if resp.StatusCode != 200 {
		t.Fatal(resp.Status)
	}
	ws := websocket.Dialer{TLSClientConfig: tc, NetDialContext: dial, HandshakeTimeout: 4 * time.Second}
	open := func(url, token, resume string) *websocket.Conn {
		c, _, e := ws.Dial(url, http.Header{"Origin": {s.cfg.Origin}})
		if e != nil {
			t.Fatal(e)
		}
		t.Cleanup(func() { c.Close() })
		c.SetReadDeadline(time.Now().Add(8 * time.Second))
		c.WriteJSON(map[string]string{"token": token, "resume": resume})
		return c
	}
	signalURL := strings.Replace(s.cfg.Origin, "https", "wss", 1) + "/ws"
	main := open(signalURL, s.token, "")
	expect(t, main, "waiting")
	id := es.wait(t, "request")
	s.Approve(id)
	key := expect(t, main, "config")["resume"].(string)
	main.WriteJSON(map[string]string{"type": "relay"})
	m := expect(t, main, "relay-ready")
	v := open(m["url"].(string), m["ticket"].(string), "")
	es.wait(t, "media")
	for _, frame := range [][]byte{{1, 1, 42}, {1, 0, 43, 44}, {2, 1, 45, 46, 47}} {
		if !s.PushVideoFrame(id, frame) {
			t.Fatal("frame rejected")
		}
		kind, b, e := v.ReadMessage()
		if e != nil || kind != websocket.BinaryMessage || !slices.Equal(b, frame) {
			t.Fatal("binary frame", e)
		}
	}
	written := videoStats{Written: 3, Bytes: 12, KeyFrames: 1, KeyBytes: 3, JpegFrames: 1, JpegBytes: 5}
	checkVideoStats(t, s, id, written)
	v.Close()
	main.WriteJSON(map[string]string{"type": "relay"})
	next := expect(t, main, "relay-ready")
	if next["ticket"] == m["ticket"] {
		t.Fatal("media ticket reused")
	}
	old := open(m["url"].(string), m["ticket"].(string), "")
	if _, _, e := old.ReadMessage(); !websocket.IsCloseError(e, 4004) {
		t.Fatal("old media ticket accepted")
	}
	resumed := open(next["url"].(string), next["ticket"].(string), "")
	es.wait(t, "media")
	checkVideoStats(t, s, id, written)
	main.WriteJSON(map[string]string{"type": "ping"})
	expect(t, main, "pong")
	main.Close()
	es.wait(t, "paused")
	if _, _, e := resumed.ReadMessage(); e == nil || strings.Contains(e.Error(), "timeout") {
		t.Fatal("old media connection survived signal loss")
	}
	main = open(signalURL, s.token, key)
	expect(t, main, "config")
	newID := es.wait(t, "resumed")
	checkVideoStats(t, s, newID, videoStats{})
	main.WriteJSON(map[string]string{"type": "relay"})
	fresh := expect(t, main, "relay-ready")
	video := open(fresh["url"].(string), fresh["ticket"].(string), "")
	es.wait(t, "media")
	if s.PushVideoFrame(id, []byte("old")) || !s.PushVideoFrame(newID, []byte("new")) {
		t.Fatal("wrong active media channel")
	}
	if _, data, err := video.ReadMessage(); err != nil || string(data) != "new" {
		t.Fatal("video did not resume", err)
	}
	main.WriteJSON(map[string]string{"type": "direct"})
	es.wait(t, "signal")
	if s.PushVideoFrame(newID, []byte("stale")) {
		t.Fatal("media still active after direct upgrade")
	}
	if _, _, e := video.ReadMessage(); e == nil || strings.Contains(e.Error(), "timeout") {
		t.Fatal("direct upgrade did not close video")
	}
	main.WriteJSON(map[string]string{"type": "relay-only"})
	es.wait(t, "signal")
	main.WriteJSON(map[string]string{"type": "relay"})
	fallback := expect(t, main, "relay-ready")
	video = open(fallback["url"].(string), fallback["ticket"].(string), "")
	es.wait(t, "media")
	s.Stop()
	if s.PushVideoFrame(newID, []byte("after-stop")) {
		t.Fatal("stale frame accepted")
	}
	if _, _, e := video.ReadMessage(); e == nil || strings.Contains(e.Error(), "timeout") {
		t.Fatal("video connection not revoked")
	}
}
