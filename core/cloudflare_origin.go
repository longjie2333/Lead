package mobile

import (
	"context"
	"errors"
	"io"
	"net"
	"net/http"
	"time"

	"github.com/cloudflare/cloudflared/connection"
	"github.com/cloudflare/cloudflared/tracing"
)

// Keep the HTTP/1.1 upgrade and deadlines used by Gorilla on both tunnel
// transports. The two ends of every connection live entirely inside Lead.
type cfOrigin struct {
	ctx       context.Context
	cancel    context.CancelFunc
	incoming  chan net.Conn
	transport *http.Transport
}

func (s *Service) newCFOrigin() *cfOrigin {
	ctx, cancel := context.WithCancel(s.ctx)
	o := &cfOrigin{ctx: ctx, cancel: cancel, incoming: make(chan net.Conn)}
	o.transport = &http.Transport{DialContext: o.dial, DisableCompression: true, IdleConnTimeout: 30 * time.Second, ResponseHeaderTimeout: 8 * time.Second}
	main := s.mainHandler()
	server := httpServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if "https://"+r.Host == s.cfg.Origin {
			main.ServeHTTP(w, r)
			return
		}
		s.mu.Lock()
		p := s.current
		var media context.Context
		if p != nil {
			media = p.media
		}
		s.mu.Unlock()
		if media == nil {
			http.NotFound(w, r)
			return
		}
		s.stream(p, media, w, r)
	}))
	go server.Serve(o)
	context.AfterFunc(ctx, func() { server.Close(); o.transport.CloseIdleConnections() })
	return o
}

func (o *cfOrigin) Addr() net.Addr { return &net.TCPAddr{IP: net.IPv4(127, 0, 0, 1)} }
func (o *cfOrigin) Close() error   { o.cancel(); return nil }
func (o *cfOrigin) Accept() (net.Conn, error) {
	select {
	case conn := <-o.incoming:
		return conn, nil
	case <-o.ctx.Done():
		return nil, net.ErrClosed
	}
}
func (o *cfOrigin) dial(ctx context.Context, _, _ string) (net.Conn, error) {
	client, server := net.Pipe()
	select {
	case o.incoming <- server:
		return client, nil
	case <-ctx.Done():
	case <-o.ctx.Done():
	}
	client.Close()
	server.Close()
	return nil, net.ErrClosed
}

func (a *cfAttempt) ProxyTCP(context.Context, connection.ReadWriteAcker, *connection.TCPRequest) error {
	return errors.New("TCP forwarding disabled")
}

func (a *cfAttempt) ProxyHTTP(w connection.ResponseWriter, tr *tracing.TracedHTTPRequest, ws bool) error {
	// A configuration probe registers with the edge but has no serving origin.
	select {
	case <-a.configured:
	default:
		return w.WriteRespHeaders(http.StatusServiceUnavailable, nil)
	}
	if a.origin == nil || !a.IsConnected() || a.ctx.Err() != nil || a.origin.ctx.Err() != nil {
		return w.WriteRespHeaders(http.StatusServiceUnavailable, nil)
	}
	host := "https://" + tr.Host
	if tr.Method != http.MethodGet || (host != a.cfg.Origin && host != a.cfg.MediaOrigin) {
		return w.WriteRespHeaders(http.StatusNotFound, nil)
	}
	r := tr.Clone(tr.Context())
	r.URL.Scheme, r.URL.Host = "http", "lead.internal"
	r.RequestURI = ""
	r.Body, r.ContentLength, r.TransferEncoding = nil, 0, nil
	r.Header.Del("Connection")
	r.Header.Del("Upgrade")
	if ws {
		r.Header.Set("Connection", "Upgrade")
		r.Header.Set("Upgrade", "websocket")
		r.Header.Set("Sec-WebSocket-Version", "13")
	}
	resp, err := a.origin.transport.RoundTrip(r)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if err := w.WriteRespHeaders(resp.StatusCode, resp.Header); err != nil {
		return err
	}
	if resp.StatusCode == http.StatusSwitchingProtocols {
		socket, ok := resp.Body.(io.ReadWriteCloser)
		if !ok || !ws {
			return errors.New("unexpected upgrade")
		}
		stop := context.AfterFunc(tr.Context(), func() { socket.Close() })
		defer stop()
		defer tr.Body.Close()
		go func() {
			io.Copy(socket, tr.Body)
			socket.Close()
		}()
	}
	_, err = io.Copy(w, resp.Body)
	return err
}
