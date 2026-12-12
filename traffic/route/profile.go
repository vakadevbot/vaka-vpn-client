package route

import (
	"encoding/base64"
	"errors"
	"net"
	"net/netip"
	"strconv"
	"strings"
)

type object = map[string]any

// Transport translates only the native profile fields understood by VakaVPN.
// No user-supplied fields are copied into top-level listener or engine settings.
func Transport(version, config string) (object, []string, error) {
	var zero []string
	fail := func() (object, []string, error) {
		return nil, nil, errors.New("invalid or unsupported AmneziaWG profile")
	}
	var number int
	switch version {
	case "xhttp", "reality", "trojan", "hysteria2":
		return proxyTransport(version, config)
	case "1", "2":
		number = 1
	case "3.1":
		number = 3
	default:
		return fail()
	}
	options := object{"version": number}
	peer := object{}
	out := object{"type": "wireguard", "name": Protected, "udp": true, "amnezia-wg-option": options, "peers": []object{peer}}
	if len(config) > 131072 {
		return fail()
	}
	keyFields := map[string]string{"PrivateKey": "private-key", "PublicKey": "public-key", "PresharedKey": "pre-shared-key", "HeaderProtectionKey": "header-protection-key"}
	rangeFields := map[string]string{"ContentPaddingAddition": "content-padding-addition", "RekeyAfterTime": "rekey-after-time", "RekeyTimeout": "rekey-timeout", "RejectAfterTime": "reject-after-time", "KeepaliveTimeout": "keepalive-timeout", "MaxHandshakeAttempts": "max-handshake-attempts"}
	var dns []string
	section := ""
	seen := map[string]bool{}
	for _, line := range strings.Split(config, "\n") {
		line = strings.TrimSpace(line)
		if line == "" {
			continue
		}
		if line == "[Interface]" && section == "" || line == "[Peer]" && section == "[Interface]" {
			section = line
			continue
		}
		k, v, ok := strings.Cut(line, "=")
		k = strings.TrimSpace(k)
		v = strings.TrimSpace(v)
		if !ok || section == "" || seen[k] || v == "" || strings.ContainsAny(v, "\r\x00") {
			return fail()
		}
		seen[k] = true
		inPeer := k == "Endpoint" || k == "AllowedIPs" || k == "PublicKey" || k == "PresharedKey" || k == "PersistentKeepalive"
		if inPeer != (section == "[Peer]") {
			return fail()
		}
		if field, ok := keyFields[k]; ok {
			key, err := base64.StdEncoding.DecodeString(v)
			if err != nil || len(key) != 32 {
				return fail()
			}
			switch k {
			case "PrivateKey":
				out[field] = v
			case "HeaderProtectionKey":
				options[field] = v
			default:
				peer[field] = v
			}
			continue
		}
		if field, ok := rangeFields[k]; ok {
			options[field] = v
			continue
		}
		switch k {
		case "Address", "AllowedIPs":
			var prefixes []string
			for _, item := range strings.Split(v, ",") {
				p, e := netip.ParsePrefix(strings.TrimSpace(item))
				if e != nil {
					return fail()
				}
				prefixes = append(prefixes, p.String())
				if k == "Address" {
					field := "ip"
					if p.Addr().Is6() {
						field = "ipv6"
					}
					if _, dup := out[field]; dup {
						return fail()
					}
					out[field] = p.String()
				}
			}
			if k == "AllowedIPs" {
				peer["allowed-ips"] = prefixes
			}
		case "DNS":
			for _, s := range strings.Split(v, ",") {
				ip, e := netip.ParseAddr(strings.TrimSpace(s))
				if e != nil || ip.Zone() != "" {
					return fail()
				}
				dns = append(dns, ip.String())
			}
		case "Endpoint":
			host, port, e := net.SplitHostPort(v)
			if e != nil {
				return fail()
			}
			if ip, e := netip.ParseAddr(host); e != nil && !domain(strings.ToLower(host)) || ip.Zone() != "" {
				return fail()
			}
			n, e := strconv.ParseUint(port, 10, 16)
			if e != nil || n == 0 {
				return fail()
			}
			peer["server"], peer["port"] = host, int(n)
		case "MTU", "PersistentKeepalive", "Jc", "Jmin", "Jmax", "S1", "S2", "S3", "S4":
			n, e := strconv.ParseUint(v, 10, 16)
			if e != nil {
				return fail()
			}
			switch k {
			case "MTU":
				out["mtu"] = int(n)
			case "PersistentKeepalive":
				out["persistent-keepalive"] = int(n)
			default:
				options[strings.ToLower(k)] = int(n)
			}
		case "H1", "H2", "H3", "H4", "I1", "I2", "I3", "I4", "I5":
			options[strings.ToLower(k)] = v
		case "RandomTrailers", "DisableCookies":
			a := "random-trailers"
			if k == "DisableCookies" {
				a = "disable-cookies"
			}
			switch strings.ToLower(v) {
			case "true", "1", "on":
				options[a] = true
			case "false", "0", "off":
				options[a] = false
			default:
				return fail()
			}
		default:
			return fail()
		}
	}
	for _, k := range []string{"PrivateKey", "PublicKey", "Endpoint", "Address", "AllowedIPs", "DNS"} {
		if !seen[k] {
			return fail()
		}
	}
	if len(dns) == 0 {
		return nil, zero, errors.New("missing tunnel DNS")
	}
	return out, dns, nil
}
