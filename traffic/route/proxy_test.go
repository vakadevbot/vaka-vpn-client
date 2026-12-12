package route

import (
	"encoding/json"
	"testing"
)

func TestProxyProfiles(t *testing.T) {
	for _, v := range []string{"xhttp", "reality", "trojan", "hysteria2"} {
		p := object{"protocol": v, "server": "192.0.2.1", "port": 443, "sni": "vpn.example.org", "credential": "12345678-0000-4000-8000-0123456789ab"}
		if v == "reality" {
			p["public_key"] = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
			p["short_id"] = "1234567890abcdef"
		}
		if v == "xhttp" {
			p["path"] = "/stream"
		}
		raw, _ := json.Marshal(p)
		for _, platform := range []string{"android", "windows"} {
			for _, policy := range []Policy{{}, {KillSwitch: true, Split: true}} {
				cfg, e := Config(platform, v, string(raw), policy, 5)
				if e != nil || cfg["tun"] == nil {
					t.Fatal(v, platform, e)
				}
			}
		}
		p["skip-cert-verify"] = true
		raw, _ = json.Marshal(p)
		if _, _, e := Transport(v, string(raw)); e == nil {
			t.Fatal("untrusted option accepted")
		}
	}
}
