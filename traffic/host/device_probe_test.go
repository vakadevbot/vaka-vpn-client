// SPDX-License-Identifier: GPL-3.0-only
package main

import (
	"context"
	"crypto/x509"
	"net"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"
)

func TestDeviceProbeStages(t *testing.T) {
	server := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/dns-query" || r.URL.Query().Get("dns") == "" || r.Header.Get("Accept") != "application/dns-message" {
			http.Error(w, "bad probe request", http.StatusBadRequest)
			return
		}
		w.Header().Set("Content-Type", "application/dns-message")
		w.Write([]byte("\x00\x00\x81\x80\x00\x01\x00\x00\x00\x00\x00\x00\x07example\x03com\x00\x00\x01\x00\x01"))
	}))
	defer server.Close()
	roots := x509.NewCertPool()
	roots.AddCert(server.Certificate())
	target := probeTarget{"local", "127.0.0.1", "127.0.0.1"}
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	dial := func(ctx context.Context, ip string) (net.Conn, error) {
		if ip != target.ip {
			t.Fatalf("unexpected destination %q", ip)
		}
		return (&net.Dialer{}).DialContext(ctx, "tcp", server.Listener.Addr().String())
	}
	if got := testTarget(ctx, target, dial, roots); got != (probeFinding{"local", "ok", "ok", "ok", 200}) {
		t.Errorf("valid HTTPS: %+v", got)
	}
	if got := testTarget(ctx, target, dial, x509.NewCertPool()); got != (probeFinding{"local", "ok", "failed", "skipped", 0}) {
		t.Errorf("untrusted TLS: %+v", got)
	}
	blocked := func(context.Context, string) (net.Conn, error) { return nil, context.DeadlineExceeded }
	if got := testTarget(ctx, target, blocked, roots); got != (probeFinding{"local", "failed", "skipped", "skipped", 0}) {
		t.Errorf("blocked tunnel: %+v", got)
	}
}
