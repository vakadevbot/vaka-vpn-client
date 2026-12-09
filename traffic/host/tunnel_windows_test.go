// SPDX-License-Identifier: GPL-3.0-only
package main

import (
	"context"
	"crypto/ecdh"
	"crypto/rand"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/netip"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/metacubex/mihomo/config"
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/hub/executor"
	"github.com/metacubex/mihomo/listener"
	"github.com/metacubex/mihomo/vakatraffic/route"
	D "github.com/miekg/dns"
)

// Drive the real Wintun interface using two names with the same physical IP.
// Only the synthetic DNS range enters the test TUN, keeping the CI host online.
func TestClassifiedTunnelLoss(t *testing.T) {
	home := t.TempDir()
	C.SetHomeDir(home)
	key := func() *ecdh.PrivateKey {
		k, e := ecdh.X25519().GenerateKey(rand.Reader)
		if e != nil {
			t.Fatal(e)
		}
		return k
	}
	b64 := base64.StdEncoding.EncodeToString
	client, server := key(), key()
	dir, _ := os.Getwd()
	awg := filepath.Join(dir, "amneziawg.exe")
	portSock, e := net.ListenPacket("udp4", "127.0.0.1:0")
	if e != nil {
		t.Fatal(e)
	}
	udp := portSock.LocalAddr().(*net.UDPAddr).Port
	portSock.Close()
	name := fmt.Sprintf("VakaTest%d", os.Getpid())
	path := filepath.Join(home, name+".conf")
	peer := fmt.Sprintf("[Interface]\nPrivateKey = %s\nAddress = 10.93.0.1/32\nListenPort = %d\n[Peer]\nPublicKey = %s\nAllowedIPs = 10.93.0.2/32\n", b64(server.Bytes()), udp, b64(client.PublicKey().Bytes()))
	if e = os.WriteFile(path, []byte(peer), 0600); e != nil {
		t.Fatal(e)
	}
	if e = exec.Command(awg, "/installtunnelservice", path).Run(); e != nil {
		t.Fatal("could not start fixture peer", e)
	}
	defer exec.Command(awg, "/uninstalltunnelservice", name).Run()
	var web net.Listener
	for i := 0; i < 60; i++ {
		web, e = net.Listen("tcp4", "10.93.0.1:0")
		if e == nil {
			break
		}
		time.Sleep(250 * time.Millisecond)
	}
	if e != nil {
		t.Fatal(e)
	}
	defer web.Close()
	ruleName := name + "-peer"
	netsh := func(args ...string) error {
		out, err := exec.Command("netsh", append([]string{"advfirewall", "firewall"}, args...)...).CombinedOutput()
		if err != nil {
			return fmt.Errorf("%v: %s", err, out)
		}
		return nil
	}
	if e = netsh("add", "rule", "name="+ruleName, "dir=in", "action=allow", "protocol=TCP", "localip=10.93.0.1", "remoteip=10.93.0.2", fmt.Sprintf("localport=%d", web.Addr().(*net.TCPAddr).Port)); e != nil {
		t.Fatal(e)
	}
	defer netsh("delete", "rule", "name="+ruleName)
	local, e := net.DialUDP("udp4", nil, &net.UDPAddr{IP: net.IPv4(192, 0, 2, 1), Port: 443})
	if e != nil {
		t.Fatal(e)
	}
	physicalIP := local.LocalAddr().(*net.UDPAddr).IP.String()
	local.Close()
	httpd := &http.Server{Handler: http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		ip, _, _ := net.SplitHostPort(r.RemoteAddr)
		fmt.Fprint(w, ip)
	})}
	go httpd.Serve(web)
	defer httpd.Close()
	dnsConn, e := net.ListenPacket("udp4", "127.0.0.1:0")
	if e != nil {
		t.Fatal(e)
	}
	dns := &D.Server{PacketConn: dnsConn, Handler: D.HandlerFunc(func(w D.ResponseWriter, r *D.Msg) {
		msg := new(D.Msg)
		msg.SetReply(r)
		for _, q := range r.Question {
			if q.Qtype == D.TypeA {
				msg.Answer = append(msg.Answer, &D.A{Hdr: D.RR_Header{Name: q.Name, Rrtype: D.TypeA, Class: D.ClassINET, Ttl: 60}, A: net.ParseIP("10.93.0.1")})
			}
		}
		w.WriteMsg(msg)
	})}
	go dns.ActivateAndServe()
	defer dns.Shutdown()
	setPeer := func(port int) {
		native := fmt.Sprintf("[Interface]\nPrivateKey = %s\nAddress = 10.93.0.2/32\nDNS = 10.93.0.1\nMTU = 1280\n[Peer]\nPublicKey = %s\nEndpoint = %s:%d\nAllowedIPs = 0.0.0.0/0\n", b64(client.Bytes()), b64(server.PublicKey().Bytes()), physicalIP, port)
		pol := route.Policy{Split: true, KillSwitch: true, Preset: route.Preset{SiteAction: "direct", Sites: []string{"*.direct.test"}}}
		settings, e := route.Config("windows", "1", native, pol, 0)
		if e != nil {
			t.Fatal(e)
		}
		tun := settings["tun"].(map[string]any)
		settings["log-level"] = "debug"
		tun["device"] = name + "T"
		tun["route-address"] = []string{"198.18.0.0/16"}
		tun["dns-mode"] = "disabled"
		tun["strict-route"] = false
		d := settings["dns"].(map[string]any)
		ns := []string{"udp://" + dnsConn.LocalAddr().String()}
		d["nameserver"] = ns
		d["direct-nameserver"] = ns
		d["use-hosts"] = false
		buf, _ := json.Marshal(settings)
		cfg, e := config.Parse(buf)
		if e != nil {
			t.Fatal(e)
		}
		executor.ApplyConfig(cfg, true)
		if !listener.GetTunConf().Enable {
			t.Fatal("test interface missing")
		}
	}
	defer executor.Shutdown()
	lookup := &net.Resolver{PreferGo: true, Dial: func(ctx context.Context, network, address string) (net.Conn, error) {
		return (&net.Dialer{}).DialContext(ctx, network, "198.18.0.2:53")
	}}
	fetch := func(host string) (string, error) {
		c, cancel := context.WithTimeout(context.Background(), 10*time.Second)
		defer cancel()
		ips, e := lookup.LookupNetIP(c, "ip4", host)
		if e != nil || len(ips) == 0 {
			return "", fmt.Errorf("synthetic DNS failed for %s", host)
		}
		if !netip.MustParsePrefix("198.18.0.0/16").Contains(ips[0].Unmap()) {
			return "", fmt.Errorf("address was outside the test TUN")
		}
		tr := &http.Transport{DisableKeepAlives: true}
		defer tr.CloseIdleConnections()
		req, _ := http.NewRequestWithContext(c, "GET", fmt.Sprintf("http://%s:%d/", ips[0].Unmap(), web.Addr().(*net.TCPAddr).Port), nil)
		res, e := tr.RoundTrip(req)
		if e != nil {
			return "", e
		}
		defer res.Body.Close()
		body, e := io.ReadAll(io.LimitReader(res.Body, 64))
		return strings.TrimSpace(string(body)), e
	}
	const direct = "app.direct.test"
	const protected = "app.direct.test.invalid"
	setPeer(udp)
	if ip, e := fetch(direct); e != nil || ip == "10.93.0.2" {
		t.Fatalf("direct path: %q, %v", ip, e)
	}
	if ip, e := fetch(protected); e != nil || ip != "10.93.0.2" {
		t.Fatalf("protected path: %q, %v", ip, e)
	}
	dead, e := net.ListenPacket("udp4", "127.0.0.1:0")
	if e != nil {
		t.Fatal(e)
	}
	defer dead.Close()
	setPeer(dead.LocalAddr().(*net.UDPAddr).Port)
	if ip, e := fetch(protected); e == nil {
		t.Fatalf("protected flow escaped the unavailable peer: %q", ip)
	}
	if ip, e := fetch(direct); e != nil || ip == "10.93.0.2" {
		t.Fatalf("exception lost: %q, %v", ip, e)
	}
	setPeer(udp)
	if ip, e := fetch(protected); e != nil || ip != "10.93.0.2" {
		t.Fatalf("peer did not recover: %q, %v", ip, e)
	}
}
