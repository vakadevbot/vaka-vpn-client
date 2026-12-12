package route

import (
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"net/netip"
	"regexp"
	"strings"
)

// Only allow transport data. Panel profiles cannot supply arbitrary mihomo
// listeners, routes, TLS verification flags or filesystem paths.
type proxyProfile struct {
	Protocol   string
	Server     string
	Port       int
	SNI        string
	Credential string
	PublicKey  string `json:"public_key"`
	ShortID    string `json:"short_id"`
	Path       string
}

var proxyID = regexp.MustCompile("^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$")
var proxyPath = regexp.MustCompile("^/[A-Za-z0-9/_-]{0,199}$")

func validServer(s string) bool {
	ip, e := netip.ParseAddr(s)
	return e == nil && ip.Zone() == "" || domain(strings.ToLower(s))
}
func proxyTransport(version, raw string) (object, []string, error) {
	var p proxyProfile
	bad := errors.New("invalid VPN transport")
	dec := json.NewDecoder(strings.NewReader(raw))
	dec.DisallowUnknownFields()
	if len(raw) > 8192 || !json.Valid([]byte(raw)) || dec.Decode(&p) != nil || p.Protocol != version || !validServer(p.Server) || !validServer(p.SNI) || p.Port < 1 || p.Port > 65535 || p.Credential == "" || len(p.Credential) > 256 {
		return nil, nil, bad
	}
	out := object{"name": Protected, "server": p.Server, "port": p.Port, "udp": true}
	switch version {
	case "hysteria2", "trojan":
		if p.PublicKey != "" || p.ShortID != "" || p.Path != "" {
			return nil, nil, bad
		}
		out["type"] = version
		out["password"] = p.Credential
		out["sni"] = p.SNI
		if version == "trojan" {
			out["client-fingerprint"] = "chrome"
		}
	case "xhttp", "reality":
		if !proxyID.MatchString(p.Credential) {
			return nil, nil, bad
		}
		out["type"] = "vless"
		out["uuid"] = p.Credential
		out["tls"] = true
		out["servername"] = p.SNI
		out["client-fingerprint"] = "chrome"
		out["packet-encoding"] = "xudp"
		if version == "reality" || p.PublicKey != "" || p.ShortID != "" {
			key, e := base64.RawURLEncoding.DecodeString(p.PublicKey)
			id, err := hex.DecodeString(p.ShortID)
			if e != nil || len(key) != 32 || err != nil || len(id) != 8 {
				return nil, nil, bad
			}
			out["reality-opts"] = object{"public-key": p.PublicKey, "short-id": p.ShortID, "support-x25519mlkem768": true}
		}
		if version == "xhttp" {
			if !proxyPath.MatchString(p.Path) {
				return nil, nil, bad
			}
			out["network"] = "xhttp"
			out["xhttp-opts"] = object{"path": p.Path, "mode": "auto"}
		} else {
			out["flow"] = "xtls-rprx-vision"
		}
	default:
		return nil, nil, bad
	}
	return out, []string{"1.1.1.1", "8.8.8.8"}, nil
}
