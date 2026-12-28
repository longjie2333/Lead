// Package mobile hosts Lead over GOST or Cloudflare Tunnel.
package mobile

import (
	"context"
	"crypto/tls"
	"crypto/x509"
	"encoding/json"
	"errors"
	"net"
	"net/url"
	"slices"
	"strconv"
	"strings"
	"time"

	"github.com/go-gost/core/connector"
	"github.com/go-gost/x/connector/tunnel"
	"github.com/go-gost/x/logger"
	"github.com/go-gost/x/metadata"
	"github.com/google/uuid"
	"github.com/quic-go/quic-go"
)

type config struct {
	Version             int
	Provider            string `json:",omitempty"`
	Origin, MediaOrigin string
	Transport           string
	Stun                []string
	BlockSelfControl    bool

	Server, ServerName string
	Username, Password string
	TunnelID, MediaID  string
	roots              *x509.CertPool

	TunnelToken string `json:",omitempty"`
}

func parse(raw string) (config, error) {
	var c config
	bad := errors.New("配置格式或隧道参数无效")
	dec := json.NewDecoder(strings.NewReader(raw))
	dec.DisallowUnknownFields()
	if !json.Valid([]byte(raw)) || dec.Decode(&c) != nil || c.Origin == c.MediaOrigin {
		return c, bad
	}
	switch c.Version {
	case 1:
		if c.Provider != "" || c.TunnelToken != "" {
			return c, bad
		}
		c.Provider = "gost"
	case 2:
		if c.Provider != "gost" && c.Provider != "cloudflare" {
			return c, bad
		}
	default:
		return c, bad
	}
	for _, o := range []string{c.Origin, c.MediaOrigin} {
		u, e := url.Parse(o)
		if e != nil || u.Scheme != "https" || u.Hostname() == "" || o != "https://"+u.Host || u.User != nil || o != strings.ToLower(o) {
			return c, bad
		}
		if c.Provider == "cloudflare" && (u.Host != u.Hostname() || !validTunnelHost(u.Host)) {
			return c, errors.New("Cloudflare 入口须使用不带端口的 HTTPS 域名")
		}
	}
	// Upgrade the two previously shipped templates in memory, preserving custom lists.
	const cloudflare = "stun:stun.cloudflare.com:3478"
	const google = "stun:stun.l.google.com:19302"
	if len(c.Stun) == 0 || slices.Equal(c.Stun, []string{cloudflare}) || slices.Equal(c.Stun, []string{cloudflare, google}) {
		c.Stun = []string{
			"stun:stun.hitv.com:3478",
			"stun:stun.miwifi.com:3478",
			"stun:stun.chat.bilibili.com:3478",
			cloudflare,
			google,
		}
	}
	for _, s := range c.Stun {
		if !strings.HasPrefix(s, "stun:") || len(s) <= 5 || strings.ContainsAny(s, " @/?#") {
			return c, bad
		}
	}
	if c.Provider == "cloudflare" {
		return c, validateCloudflare(c)
	}
	return c, validateGOST(c)
}

func validateGOST(c config) error {
	a, e := uuid.Parse(c.TunnelID)
	b, f := uuid.Parse(c.MediaID)
	if e != nil || f != nil || a == uuid.Nil || b == uuid.Nil || a == b || c.TunnelToken != "" {
		return errors.New("GOST 隧道参数无效")
	}
	h, p, e := net.SplitHostPort(c.Server)
	port, err := strconv.ParseUint(p, 10, 16)
	if e != nil || h == "" || err != nil || port == 0 || c.ServerName == "" || len(c.Username) == 0 || len(c.Username) > 255 {
		return errors.New("GOST 地址或用户名无效")
	}
	if c.Password == "REPLACE_WITH_PRIVATE_PASSWORD" {
		return errors.New("请替换模板密码，并与 GOST 服务端保持一致")
	}
	if len(c.Password) < 16 || len(c.Password) > 255 {
		return errors.New("GOST 密码须为 16–255 字节，请同步修改服务端和手机配置")
	}
	switch c.Transport {
	case "auto", "tls", "quic":
		return nil
	default:
		return errors.New("GOST 传输方式无效")
	}
}

func ValidateConfig(raw string) error { _, e := parse(raw); return e }

// Each QUIC stream owns a separate transport so video backpressure cannot block commands.
type streamConn struct {
	*quic.Stream
	parent *quic.Conn
}

func (s *streamConn) LocalAddr() net.Addr  { return s.parent.LocalAddr() }
func (s *streamConn) RemoteAddr() net.Addr { return s.parent.RemoteAddr() }
func (s *streamConn) Close() error         { return s.parent.CloseWithError(0, "") }

func dial(ctx context.Context, c config, useQUIC bool) (net.Conn, error) {
	tc := &tls.Config{RootCAs: c.roots, ServerName: c.ServerName, MinVersion: tls.VersionTLS12}
	if useQUIC {
		tc.NextProtos = []string{"h3", "quic/v1"}
		q, e := quic.DialAddr(ctx, c.Server, tc, &quic.Config{KeepAlivePeriod: 10 * time.Second, HandshakeIdleTimeout: 3 * time.Second})
		if e != nil {
			return nil, e
		}
		s, e := q.OpenStreamSync(ctx)
		if e != nil {
			q.CloseWithError(0, "")
			return nil, e
		}
		return &streamConn{s, q}, nil
	}
	return (&tls.Dialer{Config: tc}).DialContext(ctx, "tcp", c.Server)
}

// Bind directly on the authenticated tunnel connector. No empty-chain local listen path.
func bind(parent context.Context, c config, id string, useQUIC bool) (net.Listener, error) {
	ctx, cancel := context.WithTimeout(parent, 8*time.Second)
	defer cancel()
	client := tunnel.NewConnector(connector.LoggerOption(logger.Nop()), connector.AuthOption(url.UserPassword(c.Username, c.Password)))
	if e := client.Init(metadata.NewMetadata(map[string]any{"tunnel.id": id, "record.mode": "off"})); e != nil {
		return nil, e
	}
	conn, e := dial(ctx, c, useQUIC)
	if e != nil {
		return nil, e
	}
	stop := context.AfterFunc(ctx, func() { conn.Close() })
	defer stop()
	ln, e := client.(connector.Binder).Bind(ctx, conn, "tcp", ":0")
	if e != nil {
		conn.Close()
		return nil, e
	}
	return ln, nil
}
func remote(ctx context.Context, c config, id string) (net.Listener, error) {
	if c.Transport == "quic" {
		ln, e := bind(ctx, c, id, true)
		if e == nil {
			return ln, nil
		}
	}
	return bind(ctx, c, id, false)
}

// Probe both bindings without exposing a page or accepting a visitor.
func Probe(raw string) error {
	c, e := parse(raw)
	if e != nil {
		return e
	}
	if c.Provider == "cloudflare" {
		return runCloudflare(context.Background(), c, nil, nil)
	}
	for _, id := range []string{c.TunnelID, c.MediaID} {
		ln, e := remote(context.Background(), c, id)
		if e != nil {
			return errors.New("隧道连接失败，请检查证书、地址和认证")
		}
		ln.Close()
	}
	return nil
}
