//go:build windows || android

package main

import (
	"bufio"
	"fmt"
	"io"
	"net"
	"net/netip"
	"time"

	"github.com/metacubex/mihomo/tunnel/statistic"
	"github.com/metacubex/mihomo/vakatraffic/route"
)

// Report only the outbound selected for a currently open TCP socket. No destinations or traffic are logged.
func watchProbePaths(server net.Listener, owns func(net.Conn, netip.AddrPort) bool) {
	for {
		c, err := server.Accept()
		if err != nil {
			return
		}
		// Requests are a single endpoint from the local client, bounded even if it exits.
		c.SetDeadline(time.Now().Add(400 * time.Millisecond))
		line, err := bufio.NewReader(io.LimitReader(c, 96)).ReadString('\n')
		path := "UNKNOWN"
		if err == nil {
			ep, e := netip.ParseAddrPort(line[:len(line)-1])
			if e == nil && ep.Port() != 0 && owns(c, ep) {
				statistic.DefaultManager.Range(func(t statistic.Tracker) bool {
					entry := t.Info()
					m := entry.Metadata
					if m == nil || m.NetWork.String() != "tcp" || m.SrcIP.Unmap() != ep.Addr().Unmap() || m.SrcPort != ep.Port() {
						return true
					}
					for _, name := range entry.Chain {
						if name == route.Protected {
							path = "VPN"
							return false
						}
						if name == "DIRECT" {
							path = "DIRECT"
							return false
						}
					}
					return true
				})
			}
		}
		fmt.Fprintln(c, path)
		c.Close()
	}
}
