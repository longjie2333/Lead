package mobile

import (
	"bytes"
	"context"
	"crypto/tls"
	"crypto/x509"
	"encoding/base64"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"testing"
	"time"

	"github.com/cloudflare/cloudflared/client"
	"github.com/cloudflare/cloudflared/connection"
	"github.com/cloudflare/cloudflared/tunnelrpc"
	"github.com/cloudflare/cloudflared/tunnelrpc/pogs"
	rpcquic "github.com/cloudflare/cloudflared/tunnelrpc/quic"
	"github.com/gobwas/ws/wsutil"
	"github.com/google/uuid"
	"github.com/quic-go/quic-go"
)

type testRegistration struct{ token connection.TunnelToken }

func (r testRegistration) RegisterConnection(_ context.Context, auth pogs.TunnelAuth, id uuid.UUID, _ byte, opts *pogs.ConnectionOptions) (*pogs.ConnectionDetails, error) {
	if id != r.token.TunnelID || auth.AccountTag != r.token.AccountTag || !bytes.Equal(auth.TunnelSecret, r.token.TunnelSecret) || len(opts.Client.ClientID) != 16 {
		return nil, errors.New("wrong registration")
	}
	return &pogs.ConnectionDetails{UUID: uuid.New(), Location: "test", TunnelIsRemotelyManaged: true}, nil
}
func (testRegistration) UnregisterConnection(context.Context) {}
func (testRegistration) UpdateLocalConfiguration(context.Context, []byte) error {
	return errors.New("unexpected local configuration")
}

func TestCloudflareQUIC(t *testing.T) {
	s, err := NewService(cfFixture(t), secret(), make(events, 10))
	if err != nil {
		t.Fatal(err)
	}
	defer s.Stop()
	token, err := decodeTunnelToken(s.cfg.TunnelToken)
	if err != nil {
		t.Fatal(err)
	}
	ctx, stop := context.WithTimeout(t.Context(), 8*time.Second)
	defer stop()
	a := newCFAttempt(ctx, s.cfg, s.newCFOrigin())
	defer a.cancel(nil)
	cert := httptest.NewTLSServer(http.NotFoundHandler())
	defer cert.Close()
	roots := x509.NewCertPool()
	roots.AddCert(cert.Certificate())
	protocols := connection.QUIC.TLSSettings().NextProtos
	edge, err := quic.ListenAddr("127.0.0.1:0", &tls.Config{Certificates: cert.TLS.Certificates, NextProtos: protocols}, &quic.Config{EnableDatagrams: true})
	if err != nil {
		t.Fatal(err)
	}
	defer edge.Close()
	tc := &tls.Config{ServerName: "127.0.0.1", RootCAs: roots, NextProtos: protocols}
	done := make(chan error, 1)
	go func() {
		done <- a.dialEdge(token, connection.QUIC, tc, "127.0.0.1", uint16(edge.Addr().(*net.UDPAddr).Port))
	}()
	conn, err := edge.Accept(ctx)
	if err != nil {
		t.Fatal(err)
	}
	control, err := conn.AcceptStream(ctx)
	if err != nil {
		t.Fatal(err)
	}
	go tunnelrpc.NewRegistrationServer(testRegistration{token}).Serve(ctx, control)
	select {
	case <-a.registered:
	case err := <-done:
		t.Fatal(err)
	case <-ctx.Done():
		t.Fatal(ctx.Err())
	}
	stream, err := conn.OpenStreamSync(ctx)
	if err != nil {
		t.Fatal(err)
	}
	rpc, err := rpcquic.NewCloudflaredClient(ctx, stream, 3*time.Second)
	if err != nil {
		t.Fatal(err)
	}
	defer rpc.Close()
	applied, err := rpc.UpdateConfiguration(ctx, 1, []byte(cfRoutes))
	if err != nil || applied.Err != nil || applied.LastAppliedVersion != 1 {
		t.Fatal(applied, err)
	}
	page, err := conn.OpenStreamSync(ctx)
	if err != nil {
		t.Fatal(err)
	}
	page.SetDeadline(time.Now().Add(3 * time.Second))
	request := rpcquic.RequestClientStream{ReadWriteCloser: page}
	err = request.WriteConnectRequestData(s.cfg.Origin+"/", pogs.ConnectionTypeHTTP, pogs.Metadata{Key: connection.HTTPMethodKey, Val: "GET"}, pogs.Metadata{Key: connection.HTTPHostKey, Val: "lead.example.com"})
	if err != nil {
		t.Fatal(err)
	}
	if _, err := request.ReadConnectResponseData(); err != nil {
		t.Fatal(err)
	}
	body, err := io.ReadAll(page)
	if err != nil || !bytes.Contains(body, []byte("<html")) {
		t.Fatal("missing QUIC response", err)
	}
	a.cancel(nil)
	select {
	case <-done:
	case <-ctx.Done():
		t.Fatal("QUIC shutdown stalled")
	}
}

func cfFixture(t *testing.T) string {
	t.Helper()
	data, err := os.ReadFile("../deploy/lead.cloudflare.example.json")
	if err != nil {
		t.Fatal(err)
	}
	token, err := (connection.TunnelToken{AccountTag: "test", TunnelID: uuid.New(), TunnelSecret: []byte(secret())}).Encode()
	if err != nil {
		t.Fatal(err)
	}
	return strings.Replace(string(data), "REPLACE_WITH_TUNNEL_TOKEN", token, 1)
}

func TestConfigProviders(t *testing.T) {
	gost, _ := fixture(t)
	if gost.cfg.Provider != "gost" || gost.cfg.Version != 1 {
		t.Fatal("legacy config")
	}
	gost.cfg.Version = 2
	data, err := json.Marshal(gost.cfg)
	if err != nil || ValidateConfig(string(data)) != nil {
		t.Fatal("v2 gost")
	}
	raw := cfFixture(t)
	for _, transport := range []string{"auto", "quic", "http2"} {
		if err := ValidateConfig(strings.Replace(raw, "auto", transport, 1)); err != nil {
			t.Fatal(err)
		}
	}
	for _, bad := range []string{
		strings.Replace(raw, "2,", "1,", 1), strings.Replace(raw, "cloudflare", "other", 1),
		strings.Replace(raw, "tunnelToken", "unknown", 1), strings.Replace(raw, "auto", "tls", 1),
		strings.Replace(raw, "lead-media.", "lead.", 1), strings.Replace(raw, ".com", ".com:443", 1),
		strings.Replace(raw, "{", `{"server":"other",`, 1), strings.Replace(raw, "eyJ", "invalid-", 1),
	} {
		if ValidateConfig(bad) == nil {
			t.Fatal("invalid configuration accepted")
		}
	}
}

const cfRoutes = `{"ingress":[
 {"hostname":"lead.example.com","service":"http://127.0.0.1:18080"},
 {"hostname":"lead-media.example.com","service":"http://127.0.0.1:18081"},
 {"service":"http_status:404"}] }`

func TestCloudflareRoutes(t *testing.T) {
	cfg, err := parse(cfFixture(t))
	if err != nil {
		t.Fatal(err)
	}
	a := newCFAttempt(t.Context(), cfg, nil)
	defer a.cancel(nil)
	if r := a.UpdateConfig(0, []byte(cfRoutes)); r.Err != nil {
		t.Fatal(r.Err)
	}
	if r := a.UpdateConfig(0, nil); r.Err != nil {
		t.Fatal("replayed update")
	}
	bad := strings.Replace(cfRoutes, "18081", "8080", 1)
	if r := a.UpdateConfig(1, []byte(bad)); r.Err == nil || !errors.Is(context.Cause(a.ctx), errCFRoutes) {
		t.Fatal("unexpected destination accepted")
	}
}

// Drive cloudflared's actual HTTP/2 server from a local edge, including the
// configuration stream and two independently upgraded, full-duplex streams.
func TestCloudflareHTTP2(t *testing.T) {
	es := make(events, 10)
	s, err := NewService(cfFixture(t), secret(), es)
	if err != nil {
		t.Fatal(err)
	}
	defer s.Stop()
	ctx, stop := context.WithTimeout(t.Context(), 8*time.Second)
	defer stop()
	a := newCFAttempt(ctx, s.cfg, s.newCFOrigin())
	defer a.cancel(nil)
	a.Connected()
	edge, phone := net.Pipe()
	defer edge.Close()
	control := connection.NewControlStream(cfObserver(), a, &connection.TunnelProperties{}, 0, nil, nil, time.Second, nil, 0, connection.HTTP2)
	tunnel := connection.NewHTTP2Connection(phone, a, &client.ConnectionOptionsSnapshot{}, cfObserver(), 0, control, &cfLog)
	go tunnel.Serve(ctx)
	protocols := new(http.Protocols)
	protocols.SetUnencryptedHTTP2(true)
	transport := &http.Transport{Protocols: protocols, DialContext: func(context.Context, string, string) (net.Conn, error) { return edge, nil }}
	clientConn, err := transport.NewClientConn(ctx, "http", "edge.test:80")
	if err != nil {
		t.Fatal(err)
	}
	request := func(host, path, upgrade string, body io.Reader, want int) io.ReadCloser {
		t.Helper()
		req, err := http.NewRequestWithContext(ctx, "GET", "http://"+host+path, body)
		if err != nil {
			t.Fatal(err)
		}
		req.Header.Set(connection.InternalUpgradeHeader, upgrade)
		req.Header.Set("Origin", s.cfg.Origin)
		if upgrade == connection.WebsocketUpgrade {
			key := uuid.New()
			req.Header.Set("Sec-WebSocket-Key", base64.StdEncoding.EncodeToString(key[:]))
		}
		resp, err := clientConn.RoundTrip(req)
		if err != nil {
			t.Fatal(err)
		}
		if resp.StatusCode != want {
			t.Fatalf("%s%s: %s", host, path, resp.Status)
		}
		t.Cleanup(func() { resp.Body.Close() })
		return resp.Body
	}
	request("lead.example.com", "/", "", nil, 503).Close()
	update := strings.NewReader(`{"version":1,"config":` + cfRoutes + "}")
	result, err := io.ReadAll(request("edge.test", "/", connection.ConfigurationUpdate, update, 200))
	if err != nil || !bytes.Contains(result, []byte(`"lastAppliedVersion":1`)) {
		t.Fatal(string(result), err)
	}
	request("other.example.com", "/", "", nil, 404).Close()
	page, err := io.ReadAll(request("lead.example.com", "/", "", nil, 200))
	if err != nil || !bytes.Contains(page, []byte("<html")) {
		t.Fatal("page unavailable", err)
	}
	open := func(host, path, token string) io.ReadWriter {
		read, write := io.Pipe()
		t.Cleanup(func() { write.Close() })
		stream := struct {
			io.Reader
			io.Writer
		}{request(host, path, connection.WebsocketUpgrade, read, 200), write}
		if err := wsutil.WriteClientText(stream, []byte(`{"token":"`+token+`"}`)); err != nil {
			t.Fatal(err)
		}
		return stream
	}
	main := open("lead.example.com", "/ws", s.token)
	receive := func(kind string) map[string]any {
		t.Helper()
		data, err := wsutil.ReadServerText(main)
		var msg map[string]any
		if err != nil || json.Unmarshal(data, &msg) != nil || msg["type"] != kind {
			t.Fatalf("expected %s: %s %v", kind, data, err)
		}
		return msg
	}
	receive("waiting")
	id := es.wait(t, "request")
	if !s.Approve(id) || receive("config")["provider"] != "cloudflare" {
		t.Fatal("missing provider")
	}
	if err := wsutil.WriteClientText(main, []byte(`{"type":"relay"}`)); err != nil {
		t.Fatal(err)
	}
	video := open("lead-media.example.com", "/video", receive("relay-ready")["ticket"].(string))
	es.wait(t, "media")
	frame := []byte{1, 1, 42}
	if !s.PushVideoFrame(id, frame) {
		t.Fatal("frame rejected")
	}
	got, err := wsutil.ReadServerBinary(video)
	if err != nil || !bytes.Equal(got, frame) {
		t.Fatal("frame lost", err)
	}
	s.Stop()
	if _, err := wsutil.ReadServerBinary(video); err == nil || ctx.Err() != nil {
		t.Fatal("media not closed on stop", err)
	}
}
