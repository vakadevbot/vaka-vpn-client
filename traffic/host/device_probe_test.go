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

const validDNSResponse = "\x00\x00\x81\x80\x00\x01\x00\x01\x00\x00\x00\x00\x07example\x03com\x00\x00\x01\x00\x01" +
	"\xc0\x0c\x00\x01\x00\x01\x00\x00\x00\x3c\x00\x04\xc0\x00\x02\x01"

func TestDeviceProbeStages(t *testing.T) {
	server := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/dns-query" || r.URL.Query().Get("dns") == "" || r.Header.Get("Accept") != "application/dns-message" {
			http.Error(w, "bad probe request", http.StatusBadRequest)
			return
		}
		w.Header().Set("Content-Type", "application/dns-message")
		w.Write([]byte(validDNSResponse))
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

func TestProbeHTTP2Resolver(t *testing.T) {
	for _, valid := range []bool{true, false} {
		server := httptest.NewUnstartedServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			if r.ProtoMajor != 2 {
				http.Error(w, "HTTP/2 required", http.StatusHTTPVersionNotSupported)
				return
			}
			w.Header().Set("Content-Type", "application/dns-message")
			if valid {
				w.Write([]byte(validDNSResponse))
			} else {
				w.Write([]byte(validDNSResponse[:13]))
			}
		}))
		server.EnableHTTP2 = true
		server.StartTLS()
		roots := x509.NewCertPool()
		roots.AddCert(server.Certificate())
		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		got := testTarget(ctx, probeTarget{"test", "127.0.0.1", "127.0.0.1"}, func(ctx context.Context, _ string) (net.Conn, error) {
			return (&net.Dialer{}).DialContext(ctx, "tcp", server.Listener.Addr().String())
		}, roots)
		cancel()
		server.Close()
		stage := "failed"
		if valid {
			stage = "ok"
		}
		if got != (probeFinding{"test", "ok", "ok", stage, 200}) {
			t.Errorf("HTTP/2, valid response %t: %+v", valid, got)
		}
	}
}
