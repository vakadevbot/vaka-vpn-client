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
	VPNSites       []string `json:"vpn_sites"`
	VPNAndroidApps []string `json:"vpn_android_apps"`
	VPNWindowsApps []string `json:"vpn_windows_apps"`
	Name           string   `json:"name"`
	ID             string   `json:"id"`
	Sites          []string `json:"sites"`
	AndroidApps    []string `json:"android_apps"`
	WindowsApps    []string `json:"windows_apps"`
	SiteAction     string   `json:"site_action"`
	AppAction      string   `json:"app_action"`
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
	apps, vpnApps, pattern := p.AndroidApps, p.VPNAndroidApps, androidName
	if platform == "windows" {
		apps, vpnApps, pattern = p.WindowsApps, p.VPNWindowsApps, windowsName
	}
	for _, group := range []struct {
		entries []string
		mode    string
		site    bool
	}{
		{p.Sites, p.SiteAction, true}, {p.VPNSites, "vpn", true},
		{apps, p.AppAction, false}, {vpnApps, "vpn", false},
	} {
		if len(group.entries) > 250 {
			return nil, errors.New("too many traffic rules")
		}
		if len(group.entries) == 0 {
			continue
		}
		target, err := action(group.mode)
		if err != nil {
			return nil, err
		}
		for _, value := range group.entries {
			if group.site {
				entry, err := siteEntry(value)
				if err != nil {
					return nil, err
				}
				add(entry, target)
			} else {
				app := strings.TrimSpace(value)
				if len(app) > 255 || !pattern.MatchString(app) {
					return nil, fmt.Errorf("invalid %s application", platform)
				}
				add("PROCESS-NAME,"+app, target)
			}
		}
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
