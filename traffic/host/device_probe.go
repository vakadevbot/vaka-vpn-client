// SPDX-License-Identifier: GPL-3.0-only
package main

import (
	"bufio"
	"context"
	"crypto/tls"
	"crypto/x509"
	"encoding/binary"
	"io"
	"mime"
	"net"
	"net/http"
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
func testTarget(ctx context.Context, target probeTarget, dial func(context.Context, string) (net.Conn, error), roots *x509.CertPool) probeFinding {
	result := probeFinding{Name: target.name, TCP: "failed", TLS: "skipped", HTTPS: "skipped"}
	conn, err := dial(ctx, target.ip)
	if err != nil {
		return result
	}
	defer conn.Close()
	if deadline, ok := ctx.Deadline(); ok {
		conn.SetDeadline(deadline)
	}
	result.TCP, result.TLS = "ok", "failed"
	secure := tls.Client(conn, &tls.Config{ServerName: target.host, MinVersion: tls.VersionTLS12, RootCAs: roots})
	if err := secure.HandshakeContext(ctx); err != nil {
		return result
	}
	result.TLS, result.HTTPS = "ok", "failed"
	// RFC 8484 wire-format GET, querying example.com A with ID 0.
	const path = "/dns-query?dns=AAABAAABAAAAAAAAB2V4YW1wbGUDY29tAAABAAE"
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, "https://"+target.host+path, nil)
	if err != nil {
		return result
	}
	req.Close = true
	req.Header.Set("Accept", "application/dns-message")
	if err := req.Write(secure); err != nil {
		return result
	}
	resp, err := http.ReadResponse(bufio.NewReader(io.LimitReader(secure, 64*1024)), req)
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
	if err == nil && len(body) > 12 && len(body) <= 8192 &&
		binary.BigEndian.Uint16(body[:2]) == 0 && body[2]&0x80 != 0 {
		result.HTTPS = "ok"
	}
	return result
}
