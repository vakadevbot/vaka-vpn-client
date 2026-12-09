// Package route compiles device traffic settings into the ordered matching
// rules consumed by the tunnel. Policy data never contains raw engine rules.
package route

import (
	"errors"
	"fmt"
	"net/netip"
	"regexp"
	"strings"
)

const Protected = "VakaVPN"

type Preset struct {
	Name        string   `json:"name"`
	ID          string   `json:"id"`
	Sites       []string `json:"sites"`
	AndroidApps []string `json:"android_apps"`
	WindowsApps []string `json:"windows_apps"`
	SiteAction  string   `json:"site_action"`
	AppAction   string   `json:"app_action"`
}

type Policy struct {
	Split      bool `json:"split"`
	KillSwitch bool `json:"kill_switch"`
	Preset
}

var label = regexp.MustCompile(`^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$`)
var androidName = regexp.MustCompile(`^[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)*$`)
var windowsName = regexp.MustCompile(`(?i)^[^\\/:*?"<>|\x00-\x1f,]+\.exe$`)

func domain(s string) bool {
	if len(s) == 0 || len(s) > 253 || strings.Trim(s, ".0123456789") == "" {
		return false
	}
	for _, part := range strings.Split(s, ".") {
		if !label.MatchString(part) {
			return false
		}
	}
	return true
}

func siteEntry(s string) (string, error) {
	s = strings.ToLower(strings.TrimSpace(s))
	if ip, err := netip.ParseAddr(s); err == nil {
		if ip.Zone() != "" {
			return "", errors.New("scoped IP in site rule")
		}
		s = netip.PrefixFrom(ip, ip.BitLen()).String()
	}
	if p, err := netip.ParsePrefix(s); err == nil {
		kind := "IP-CIDR"
		if p.Addr().Is6() {
			kind = "IP-CIDR6"
		}
		return kind + "," + p.Masked().String(), nil
	}
	host := strings.TrimSuffix(s, ".")
	if !domain(strings.TrimPrefix(host, "*.")) {
		return "", errors.New("invalid domain or IP subnet")
	}
	if strings.HasPrefix(host, "*.") {
		return "DOMAIN-WILDCARD," + host, nil
	}
	return "DOMAIN," + host, nil
}

func action(s string) (string, error) {
	switch s {
	case "direct":
		return "DIRECT", nil
	case "vpn":
		return Protected, nil
	}
	return "", errors.New("unknown traffic action")
}

func (p Policy) Rules(platform string) ([]string, error) {
	if platform != "android" && platform != "windows" {
		return nil, errors.New("unsupported traffic platform")
	}
	if !p.Split {
		return []string{"MATCH," + Protected}, nil
	}
	var via, direct []string
	var selective bool
	add := func(key, target string) {
		if target == Protected {
			via = append(via, key+","+target)
			selective = true
		} else {
			direct = append(direct, key+",DIRECT")
		}
	}
	if len(p.Sites) > 250 {
		return nil, errors.New("too many site rules")
	}
	for _, s := range p.Sites {
		entry, e := siteEntry(s)
		if e != nil {
			return nil, e
		}
		target, e := action(p.SiteAction)
		if e != nil {
			return nil, e
		}
		add(entry, target)
	}
	apps, pattern := p.AndroidApps, androidName
	if platform == "windows" {
		apps, pattern = p.WindowsApps, windowsName
	}
	if len(apps) > 250 {
		return nil, errors.New("too many application rules")
	}
	for _, app := range apps {
		app = strings.TrimSpace(app)
		if len(app) > 255 || !pattern.MatchString(app) {
			return nil, fmt.Errorf("invalid %s application", platform)
		}
		target, e := action(p.AppAction)
		if e != nil {
			return nil, e
		}
		add("PROCESS-NAME,"+app, target)
	}
	// Explicitly protected destinations win ties with direct exceptions.
	rules := append(via, direct...)
	for i, r := range rules {
		if strings.HasPrefix(r, "IP-CIDR") {
			rules[i] = r + ",no-resolve"
		}
	}
	fallback := Protected
	if selective && !p.KillSwitch {
		fallback = "DIRECT"
	}
	return append(rules, "MATCH,"+fallback), nil
}
