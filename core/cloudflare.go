package mobile

import (
	"context"
	"crypto/tls"
	"encoding/base64"
	"encoding/json"
	"errors"
	"math/rand/v2"
	"net"
	"net/netip"
	"regexp"
	"runtime"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/cloudflare/cloudflared/client"
	"github.com/cloudflare/cloudflared/connection"
	"github.com/cloudflare/cloudflared/connection/dialopts"
	"github.com/cloudflare/cloudflared/features"
	"github.com/cloudflare/cloudflared/tlsconfig"
	"github.com/cloudflare/cloudflared/tunnelrpc/pogs"
	"github.com/google/uuid"
	"github.com/rs/zerolog"
)

var tunnelHost = regexp.MustCompile("^([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?[.])+[a-z]{2,63}$")

func validTunnelHost(host string) bool {
	return len(host) <= 253 && tunnelHost.MatchString(host)
}

func validateCloudflare(c config) error {
	if c.Server != "" || c.ServerName != "" || c.Username != "" || c.Password != "" || c.TunnelID != "" || c.MediaID != "" {
		return errors.New("Cloudflare 配置中含有 GOST 参数")
	}
	switch c.Transport {
	case "auto", "http2", "quic":
	default:
		return errors.New("Cloudflare 传输方式须为 auto、quic 或 http2")
	}
	_, err := decodeTunnelToken(c.TunnelToken)
	return err
}

func decodeTunnelToken(raw string) (connection.TunnelToken, error) {
	var token connection.TunnelToken
	data, err := base64.StdEncoding.DecodeString(raw)
	if err != nil || json.Unmarshal(data, &token) != nil || token.TunnelID == uuid.Nil || token.AccountTag == "" || len(token.TunnelSecret) == 0 {
		return token, errors.New("Cloudflare Tunnel Token 无效，请复制完整令牌")
	}
	if token.Endpoint != "" && token.Endpoint != "us" && token.Endpoint != "fed" {
		return token, errors.New("不支持此 Cloudflare Tunnel 区域")
	}
	return token, nil
}

// The observer owns a process-wide metrics registry and event dispatcher.
var cfLog = zerolog.Nop()
var cfObserver = sync.OnceValue(func() *connection.Observer { return connection.NewObserver(&cfLog) })

// Only HTTP and WebSocket streams are supported. Never route private network traffic.
type httpOnly struct{}

func (httpOnly) Snapshot() features.FeatureSnapshot { return features.FeatureSnapshot{} }
func (httpOnly) Serve(ctx context.Context) error {
	<-ctx.Done()
	return ctx.Err()
}
func (httpOnly) RegisterUdpSession(context.Context, uuid.UUID, net.IP, uint16, time.Duration, string) (*pogs.RegisterUdpSessionResponse, error) {
	return nil, connection.ErrUnsupportedRPCUDPRegistration
}
func (httpOnly) UnregisterUdpSession(context.Context, uuid.UUID, string) error {
	return connection.ErrUnsupportedRPCUDPUnregistration
}

// Registration and the initial configuration can arrive in either order.
type cfAttempt struct {
	ctx        context.Context
	cfg        config
	origin     *cfOrigin
	registered chan struct{}
	configured chan struct{}
	mu         sync.Mutex
	version    int32
	cancel     context.CancelCauseFunc
}

func newCFAttempt(parent context.Context, cfg config, origin *cfOrigin) *cfAttempt {
	ctx, cancel := context.WithCancelCause(parent)
	return &cfAttempt{
		ctx: ctx, cancel: cancel, cfg: cfg, origin: origin, version: -1,
		registered: make(chan struct{}), configured: make(chan struct{}),
	}
}

func (a *cfAttempt) Connected() {
	a.mu.Lock()
	defer a.mu.Unlock()
	if !a.IsConnected() {
		close(a.registered)
	}
}

func (a *cfAttempt) IsConnected() bool {
	select {
	case <-a.registered:
		return true
	default:
		return false
	}
}
func (a *cfAttempt) GetConfigJSON() ([]byte, error) {
	return nil, errors.New("remote configuration required")
}
func (a *cfAttempt) GetOriginProxy() (connection.OriginProxy, error) { return a, nil }

var errCFRoutes = errors.New("请检查 Cloudflare Tunnel 的网页和媒体域名、路径及服务端口 18080、18081")

func (a *cfAttempt) UpdateConfig(version int32, data []byte) *pogs.UpdateConfigurationResponse {
	a.mu.Lock()
	defer a.mu.Unlock()
	if version <= a.version {
		return &pogs.UpdateConfigurationResponse{LastAppliedVersion: a.version}
	}
	var config struct {
		Ingress []struct{ Hostname, Service, Path string }
	}
	// Services are route identifiers. No address from the dashboard is dialed.
	routes := map[string]string{
		a.cfg.Origin[8:]:      "http://127.0.0.1:18080",
		a.cfg.MediaOrigin[8:]: "http://127.0.0.1:18081",
	}
	if json.Unmarshal(data, &config) == nil {
		for _, rule := range config.Ingress {
			host := strings.ToLower(rule.Hostname)
			if service, ok := routes[host]; ok && rule.Path == "" && strings.TrimSuffix(rule.Service, "/") == service {
				delete(routes, host)
			}
		}
	}
	if len(routes) != 0 {
		a.cancel(errCFRoutes)
		return &pogs.UpdateConfigurationResponse{LastAppliedVersion: a.version, Err: errCFRoutes}
	}
	if a.version < 0 {
		close(a.configured)
	}
	a.version = version
	return &pogs.UpdateConfigurationResponse{LastAppliedVersion: version}
}

func (a *cfAttempt) serve(token connection.TunnelToken, protocol connection.Protocol, region string) error {
	settings := protocol.TLSSettings()
	tc, err := tlsconfig.CreateTunnelConfig("", settings.ServerName)
	if err != nil {
		return err
	}
	tc.NextProtos = settings.NextProtos
	if token.Endpoint != "" {
		region = token.Endpoint + "-" + region
	}
	return a.dialEdge(token, protocol, tc, region+".v2.argotunnel.com", 7844)
}

func (a *cfAttempt) dialEdge(token connection.TunnelToken, protocol connection.Protocol, tc *tls.Config, host string, port uint16) error {
	ctx := a.ctx
	clientConfig, err := client.NewConfig("2026.12.2", runtime.GOOS+"_"+runtime.GOARCH, httpOnly{})
	if err != nil {
		return err
	}
	props := &connection.TunnelProperties{Credentials: token.Credentials()}
	control := func(ip net.IP) connection.ControlStreamHandler {
		return connection.NewControlStream(cfObserver(), a, props, 0, ip, nil, 8*time.Second, nil, 0, protocol)
	}
	if protocol == connection.HTTP2 {
		dialer := tls.Dialer{Config: tc, NetDialer: &net.Dialer{KeepAliveConfig: net.KeepAliveConfig{
			Enable: true, Idle: 15 * time.Second, Interval: 5 * time.Second, Count: 3,
		}}}
		conn, err := dialer.DialContext(ctx, "tcp", net.JoinHostPort(host, strconv.Itoa(int(port))))
		if err != nil {
			return err
		}
		defer conn.Close()
		stop := context.AfterFunc(ctx, func() { conn.Close() })
		defer stop()
		opts := clientConfig.ConnectionOptionsSnapshot(conn.LocalAddr().(*net.TCPAddr).IP, 0)
		h2 := connection.NewHTTP2Connection(conn, a, opts, cfObserver(), 0, control(conn.RemoteAddr().(*net.TCPAddr).IP), &cfLog)
		return h2.Serve(ctx)
	}
	ips, err := net.DefaultResolver.LookupNetIP(ctx, "ip", host)
	if err != nil || len(ips) == 0 {
		return errors.New("Cloudflare edge DNS lookup failed")
	}
	// Keep the resolver's address-family preference on IPv4-only mobile networks.
	edge := netip.AddrPortFrom(ips[0].Unmap(), port)
	qc := connection.NewQUICConfig(edge, connection.QUICConfigOptions{})
	conn, err := connection.DialQuic(ctx, qc, tc, edge, nil, 0, &cfLog, dialopts.DialOpts{SkipPortReuse: true})
	if err != nil {
		return err
	}
	defer conn.CloseWithError(0, "")
	opts := clientConfig.ConnectionOptionsSnapshot(conn.LocalAddr().(*net.UDPAddr).IP, 0)
	tunnel := connection.NewTunnelConnection(ctx, conn, 0, a, httpOnly{}, control(edge.Addr().AsSlice()), opts, 8*time.Second, 10*time.Second, 0, &cfLog)
	return tunnel.Serve(ctx)
}

func runCloudflare(parent context.Context, c config, origin *cfOrigin, ready func()) error {
	token, err := decodeTunnelToken(c.TunnelToken)
	if err != nil {
		return err
	}
	protocols := []connection.Protocol{connection.QUIC, connection.HTTP2}
	if c.Transport == "http2" {
		protocols = protocols[1:]
	}
	if c.Transport == "quic" {
		protocols = protocols[:1]
	}
	regions := []string{"region1", "region2"}
	if rand.IntN(2) == 1 {
		regions[0], regions[1] = regions[1], regions[0]
	}
	for i, protocol := range protocols {
		a := newCFAttempt(parent, c, origin)
		timer := time.AfterFunc(12*time.Second, func() { a.cancel(context.DeadlineExceeded) })
		done := make(chan struct{})
		go func() {
			defer close(done)
			a.cancel(a.serve(token, protocol, regions[i]))
		}()
		select {
		case <-a.ctx.Done():
		case <-a.registered:
		}
		select {
		case <-a.ctx.Done():
		case <-a.configured:
		}
		connected := timer.Stop() && a.ctx.Err() == nil
		if connected {
			if origin == nil {
				a.cancel(nil)
			} else {
				ready()
			}
		}
		<-done
		if connected {
			return nil
		}
		if errors.Is(context.Cause(a.ctx), errCFRoutes) {
			return errCFRoutes
		}
		if parent.Err() != nil {
			return parent.Err()
		}
	}
	return errors.New("Cloudflare 隧道连接失败，请检查 Tunnel Token、路由和网络出站端口 7844")
}
