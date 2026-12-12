// SPDX-License-Identifier: GPL-3.0-only
package main

import (
	"context"
	"crypto/tls"
	"crypto/x509"
	"errors"
	"io"
	"mime"
	"net"
	"net/http"
	"sync/atomic"

	"golang.org/x/net/dns/dnsmessage"
)

type probeTarget struct {
	name, ip, host string
}

type probeFinding struct {
	Name   string `json:"name"`
	TCP    string `json:"tcp"`
	TLS    string `json:"tls"`
	HTTPS  string `json:"https"`
	Status int    `json:"status"`
}

// All three stages use the same tunnel socket. The literal destination avoids an
// external resolver, while SNI and certificate verification use the operator's name.
func testTarget(ctx context.Context, target probeTarget, dial func(context.Context, string) (net.Conn, error), roots *x509.CertPool, progress ...func(probeFinding)) probeFinding {
	result := probeFinding{Name: target.name, TCP: "failed", TLS: "skipped", HTTPS: "skipped"}
	if len(progress) > 0 {
		defer func() { progress[0](result) }()
	}
	conn, err := dial(ctx, target.ip)
	if err != nil {
		return result
	}
	defer conn.Close()
	if deadline, ok := ctx.Deadline(); ok {
		conn.SetDeadline(deadline)
	}
	result.TCP, result.TLS = "ok", "failed"
	if len(progress) > 0 {
		progress[0](probeFinding{Name: target.name, TCP: "ok", TLS: "pending", HTTPS: "pending"})
	}
	secure := tls.Client(conn, &tls.Config{
		ServerName: target.host,
		MinVersion: tls.VersionTLS12,
		RootCAs:    roots,
		NextProtos: []string{"h2", "http/1.1"},
	})
	if err := secure.HandshakeContext(ctx); err != nil {
		return result
	}
	result.TLS, result.HTTPS = "ok", "failed"
	if len(progress) > 0 {
		progress[0](probeFinding{Name: target.name, TCP: "ok", TLS: "ok", HTTPS: "pending"})
	}
	// RFC 8484 wire-format GET, querying example.com A with ID 0.
	const path = "/dns-query?dns=AAABAAABAAAAAAAAB2V4YW1wbGUDY29tAAABAAE"
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, "https://"+target.host+path, nil)
	if err != nil {
		return result
	}
	req.Header.Set("Accept", "application/dns-message")
	// Some DoH operators require HTTP/2. Let net/http select the protocol
	// negotiated on this verified tunnel connection; never open a fallback path.
	var claimed atomic.Bool
	transport := &http.Transport{
		ForceAttemptHTTP2:      true,
		MaxResponseHeaderBytes: 64 * 1024,
		DialTLSContext: func(context.Context, string, string) (net.Conn, error) {
			if !claimed.CompareAndSwap(false, true) {
				return nil, errors.New("tunnel socket already used")
			}
			return secure, nil
		},
	}
	defer transport.CloseIdleConnections()
	resp, err := transport.RoundTrip(req)
	if err != nil {
		return result
	}
	defer resp.Body.Close()
	result.Status = resp.StatusCode
	kind, _, _ := mime.ParseMediaType(resp.Header.Get("Content-Type"))
	if resp.StatusCode != http.StatusOK || kind != "application/dns-message" {
		return result
	}
	body, err := io.ReadAll(io.LimitReader(resp.Body, 8193))
	var reply dnsmessage.Message
	if err == nil && len(body) <= 8192 && reply.Unpack(body) == nil &&
		reply.Response && !reply.Truncated && reply.ID == 0 && reply.RCode == dnsmessage.RCodeSuccess &&
		len(reply.Questions) == 1 && reply.Questions[0].Name.String() == "example.com." &&
		reply.Questions[0].Type == dnsmessage.TypeA && reply.Questions[0].Class == dnsmessage.ClassINET && len(reply.Answers) > 0 {
		result.HTTPS = "ok"
	}
	return result
}
