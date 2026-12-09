package route

import (
	"errors"
	"net/netip"
)

// Config is used by both native clients. The Android VPN service owns the TUN
// descriptor; Windows lets the router open its own Wintun adapter.
func Config(platform, version, native string, policy Policy, tunFD int) (map[string]any, error) {
	rules, err := policy.Rules(platform)
	if err != nil {
		return nil, err
	}
	proxy, dns, err := Transport(version, native)
	if err != nil {
		return nil, err
	}
	var resolvers []string
	for _, s := range dns {
		addr, err := netip.ParseAddr(s)
		if err != nil {
			return nil, err
		}
		resolvers = append(resolvers, "udp://"+netip.AddrPortFrom(addr, 53).String()+"#"+Protected)
	}
	tun := object{
		"enable": true, "device": "VakaVPN-Traffic", "stack": "mips", "mtu": 1280,
		"strict-route": true, "dns-hijack": []string{"any:53"},
		"auto-route": platform == "windows", "auto-detect-interface": platform == "windows",
	}
	if platform == "android" {
		if tunFD <= 0 {
			return nil, errors.New("VPN descriptor missing")
		}
		tun["file-descriptor"] = tunFD
	}
	return object{
		"mode": "rule", "ipv6": true, "log-level": "silent", "allow-lan": false,
		"geo-auto-update": false, "profile": object{"store-selected": false, "store-fake-ip": false},
		"dns": object{"enable": true, "enhanced-mode": "fake-ip", "ipv6": true,
			"fake-ip-range": "198.18.0.1/16", "fake-ip-range6": "fdfe:dcba:9876::1/64",
			"fake-ip-filter": []string{}, "use-system-hosts": false,
			"nameserver": resolvers, "fallback": []string{},
			"proxy-server-nameserver": []string{"system"}, "direct-nameserver": []string{"system"}},
		"sniffer": object{"enable": policy.Split && (len(policy.Sites)+len(policy.VPNSites) > 0), "override-destination": true, "parse-pure-ip": true,
			"sniff": object{"HTTP": object{"ports": []string{"80", "8080"}}, "TLS": object{"ports": []string{"443", "8443"}}, "QUIC": object{"ports": []string{"443"}}}},
		"tun": tun, "proxies": []object{proxy}, "rules": rules,
	}, nil
}
