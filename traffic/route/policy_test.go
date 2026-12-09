package route

import (
	"crypto/ecdh"
	"crypto/rand"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"testing"
	"time"
)

func nativeFixture(t *testing.T, endpoint string) string {
	t.Helper()
	local, err := ecdh.X25519().GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	peer, err := ecdh.X25519().GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	return fmt.Sprintf("[Interface]\nPrivateKey = %s\nAddress = 10.77.0.2/32\nDNS = 1.1.1.1\nMTU = 1280\nJc = 4\nH1 = 1234-1244\nRandomTrailers = on\n[Peer]\nPublicKey = %s\nAllowedIPs = 0.0.0.0/0, ::/0\nEndpoint = %s\nPersistentKeepalive = 25\n", base64.StdEncoding.EncodeToString(local.Bytes()), base64.StdEncoding.EncodeToString(peer.PublicKey().Bytes()), endpoint)
}

func TestRules(t *testing.T) {
	p := Policy{Split: true, KillSwitch: true, Preset: Preset{Sites: []string{"*.RU", "192.0.2.3/24", "2001:db8::1"}, SiteAction: "direct", AppAction: "vpn", AndroidApps: []string{"org.example.test"}, WindowsApps: []string{"test.exe"}}}
	for _, platform := range []string{"android", "windows"} {
		rules, err := p.Rules(platform)
		if err != nil {
			t.Fatal(err)
		}
		if rules[len(rules)-1] != "MATCH,VakaVPN" || !slices.Contains(rules, "DOMAIN-WILDCARD,*.ru,DIRECT") || !slices.Contains(rules, "IP-CIDR6,2001:db8::1/128,DIRECT,no-resolve") || !slices.Contains(rules, "IP-CIDR,192.0.2.0/24,DIRECT,no-resolve") {
			t.Fatal(rules)
		}
		if rules[0] != "PROCESS-NAME,org.example.test,VakaVPN" && platform == "android" || rules[0] != "PROCESS-NAME,test.exe,VakaVPN" && platform == "windows" {
			t.Fatal(rules)
		}
	}
	p.Sites = []string{"*,DIRECT"}
	if _, err := p.Rules("android"); err == nil {
		t.Fatal("accepted injected rule")
	}
}

// Runs the pinned userspace data plane against loopback fixtures. No host route
// is changed. OS-level capture is exercised separately on the platform runners.
func TestUnavailablePeer(t *testing.T) {
	bin := os.Getenv("VAKA_TRAFFIC_TEST_ENGINE")
	if bin == "" {
		t.Skip("set VAKA_TRAFFIC_TEST_ENGINE to the pinned router executable")
	}
	origin := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) { w.WriteHeader(204) }))
	defer origin.Close()
	originAddr := origin.Listener.Addr().(*net.TCPAddr)
	unavailable, e := net.ListenPacket("udp4", "127.0.0.1:0")
	if e != nil {
		t.Fatal(e)
	}
	defer unavailable.Close()
	p := Policy{Split: true, KillSwitch: true, Preset: Preset{Sites: []string{"*.direct.test"}, SiteAction: "direct"}}
	cfg, e := Config("windows", "3.1", nativeFixture(t, unavailable.LocalAddr().String()), p, 0)
	if e != nil {
		t.Fatal(e)
	}
	listener, e := net.Listen("tcp4", "127.0.0.1:0")
	if e != nil {
		t.Fatal(e)
	}
	port := listener.Addr().(*net.TCPAddr).Port
	listener.Close()
	cfg["tun"] = object{"enable": false}
	cfg["mixed-port"] = port
	cfg["hosts"] = object{"example.direct.test": "127.0.0.1", "example.direct.test.invalid": "127.0.0.1"}
	dir := t.TempDir()
	conf := filepath.Join(dir, "profile.json")
	data, e := json.Marshal(cfg)
	if e != nil {
		t.Fatal(e)
	}
	if e = os.WriteFile(conf, data, 0600); e != nil {
		t.Fatal(e)
	}
	cmd := exec.Command(bin, "-d", dir, "-f", conf)
	if e = cmd.Start(); e != nil {
		t.Fatal(e)
	}
	defer func() { cmd.Process.Kill(); cmd.Wait() }()
	proxy := fmt.Sprintf("socks5h://127.0.0.1:%d", port)
	probe := func(host string) bool {
		c := exec.Command("curl", "-sf", "--noproxy", "", "--max-time", "2", "--proxy", proxy, fmt.Sprintf("http://%s:%d/", host, originAddr.Port))
		return c.Run() == nil
	}
	end := time.Now().Add(8 * time.Second)
	for !probe("example.direct.test") {
		if time.Now().After(end) {
			t.Fatal("direct exception failed")
		}
		time.Sleep(50 * time.Millisecond)
	}
	if probe("example.direct.test.invalid") {
		t.Fatal("protected flow escaped while VPN peer was unavailable")
	}
	if !probe("example.direct.test") {
		t.Fatal("exception unavailable after protected flow failed")
	}
}

func TestIndependentDirections(t *testing.T) {
	p := Policy{Split: true, KillSwitch: true, Preset: Preset{SiteAction: "direct", AppAction: "direct", Sites: []string{"*.ru"}, VPNSites: []string{"office.ru"}, AndroidApps: []string{"org.example.direct"}, VPNAndroidApps: []string{"org.example.via"}, WindowsApps: []string{"direct.exe"}, VPNWindowsApps: []string{"via.exe"}}}
	for _, platform := range []string{"android", "windows"} {
		rules, err := p.Rules(platform)
		if err != nil {
			t.Fatal(err)
		}
		if rules[0] != "DOMAIN,office.ru,VakaVPN" || !slices.Contains(rules, "DOMAIN-WILDCARD,*.ru,DIRECT") || len(rules) != 5 || rules[4] != "MATCH,VakaVPN" {
			t.Fatal(platform, rules)
		}
	}
}
