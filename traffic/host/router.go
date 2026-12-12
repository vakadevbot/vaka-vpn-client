//go:build windows || android

// SPDX-License-Identifier: GPL-3.0-only
// This executable is built inside the pinned mihomo module. Platform clients
// communicate with it through a private socket or a protected service file.
package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/common/utils"
	"github.com/metacubex/mihomo/config"
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/hub/executor"
	"github.com/metacubex/mihomo/listener"
	"github.com/metacubex/mihomo/tunnel"
	"github.com/metacubex/mihomo/tunnel/statistic"
	"github.com/metacubex/mihomo/vakatraffic/route"
	"io"
	"net"
	"net/netip"
	"os"
	"sync"
	"time"
)

type request struct {
	PhysicalDNS []string     `json:"physical_dns"`
	Protocol    string       `json:"protocol"`
	Config      string       `json:"config"`
	Policy      route.Policy `json:"policy"`
}

func validate(platform string) {
	var policy route.Policy
	if json.NewDecoder(io.LimitReader(os.Stdin, 131073)).Decode(&policy) != nil {
		os.Exit(1)
	}
	if _, err := policy.Rules(platform); err != nil {
		os.Exit(1)
	}
}
func apply(home, platform string, req request, fd int) error {
	C.SetHomeDir(home)
	data, err := route.Config(platform, req.Protocol, req.Config, req.Policy, fd)
	if err != nil {
		return err
	}
	if platform == "android" {
		resolvers := make([]string, 0, len(req.PhysicalDNS))
		for _, raw := range req.PhysicalDNS {
			ip, err := netip.ParseAddr(raw)
			if err != nil {
				return errors.New("invalid physical DNS address")
			}
			resolvers = append(resolvers, "udp://"+netip.AddrPortFrom(ip, 53).String())
		}
		if len(resolvers) > 0 {
			dns := data["dns"].(map[string]any)
			dns["direct-nameserver"] = resolvers
			dns["proxy-server-nameserver"] = resolvers
		}
	}
	raw, err := json.Marshal(data)
	if err != nil {
		return err
	}
	cfg, err := config.Parse(raw)
	if err != nil {
		return errors.New("invalid tunnel configuration")
	}
	executor.ApplyConfig(cfg, true)
	if !listener.GetTunConf().Enable {
		return errors.New("traffic interface unavailable")
	}
	// Close connections made under previous policy. Existing direct sockets must
	// not outlive removal of a bypass rule.
	statistic.DefaultManager.Range(func(c statistic.Tracker) bool { c.Close(); return true })
	return nil
}

func probe() bool {
	proxy := tunnel.Proxies()[route.Protected]
	if proxy == nil {
		return false
	}
	expected, _ := utils.NewUnsignedRanges[uint16]("204")
	for _, url := range []string{"https://connectivitycheck.gstatic.com/generate_204", "https://cp.cloudflare.com/generate_204"} {
		ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
		_, err := proxy.URLTest(ctx, url, expected)
		cancel()
		if err == nil && proxy.AliveForTestUrl(url) {
			return true
		}
	}
	return false
}

// Test only the chosen outbound. This process never installs routes or starts a TUN.
func deviceProbe() int {
	var req request
	if err := json.NewDecoder(io.LimitReader(os.Stdin, 140000)).Decode(&req); err != nil {
		return 2
	}
	transport, _, err := route.Transport(req.Protocol, req.Config)
	if err != nil {
		return 2
	}
	proxy, err := adapter.ParseProxy(transport)
	if err != nil {
		return 2
	}
	ctx, cancel := context.WithTimeout(context.Background(), 18*time.Second)
	defer cancel()
	targets := []probeTarget{
		{"Cloudflare", "1.1.1.1", "cloudflare-dns.com"},
		{"Google", "8.8.8.8", "dns.google"},
		{"Quad9", "9.9.9.9", "dns.quad9.net"},
	}
	dial := func(ctx context.Context, address string) (net.Conn, error) {
		return proxy.DialContext(ctx, &C.Metadata{NetWork: C.TCP, DstIP: netip.MustParseAddr(address), DstPort: 443})
	}
	report := make([]probeFinding, len(targets))
	var group sync.WaitGroup
	var lock sync.Mutex
	for i, t := range targets {
		report[i] = probeFinding{Name: t.name, TCP: "pending", TLS: "pending", HTTPS: "pending"}
	}
	publish := func(index int, finding probeFinding) {
		lock.Lock()
		defer lock.Unlock()
		report[index] = finding
		body, _ := json.Marshal(map[string]any{"targets": report})
		fmt.Printf("VAKA_STAGE/1 %s\n", body)
	}
	publish(0, report[0])
	for i, target := range targets {
		group.Add(1)
		go func(i int, target probeTarget) {
			defer group.Done()
			testTarget(ctx, target, dial, nil, func(step probeFinding) { publish(i, step) })
		}(i, target)
	}
	group.Wait()
	body, err := json.Marshal(map[string]any{"targets": report})
	if err != nil {
		return 2
	}
	fmt.Printf("VAKA_PROBE/1 %s\n", body)
	return 0
}
