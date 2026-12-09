//go:build windows

// SPDX-License-Identifier: GPL-3.0-only

package main

import (
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"regexp"
	"unsafe"

	"github.com/metacubex/mihomo/hub/executor"
	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/svc"
)

type service struct{ home string }

func (s service) load() error {
	b, e := os.ReadFile(filepath.Join(s.home, "traffic.dpapi"))
	if e != nil {
		return e
	}
	if len(b) == 0 || len(b) > 512*1024 {
		return errors.New("invalid policy file")
	}
	var plain windows.DataBlob
	in := windows.DataBlob{Size: uint32(len(b)), Data: &b[0]}
	if e = windows.CryptUnprotectData(&in, nil, nil, 0, nil, 1, &plain); e != nil {
		return e
	}
	defer windows.LocalFree(windows.Handle(unsafe.Pointer(plain.Data)))
	bytes := unsafe.Slice(plain.Data, plain.Size)
	defer func() {
		for i := range bytes {
			bytes[i] = 0
		}
	}()
	var req request
	if e = json.Unmarshal(bytes, &req); e != nil {
		return e
	}
	return apply(s.home, "windows", req, 0)
}

func (s service) Execute(_ []string, controls <-chan svc.ChangeRequest, report chan<- svc.Status) (bool, uint32) {
	report <- svc.Status{State: svc.StartPending, WaitHint: 20000}
	if s.load() != nil {
		return true, 1
	}
	defer executor.Shutdown()
	status := svc.Status{State: svc.Running, Accepts: svc.AcceptStop | svc.AcceptShutdown | svc.AcceptParamChange}
	report <- status
	for ctl := range controls {
		switch ctl.Cmd {
		case svc.Stop, svc.Shutdown:
			report <- svc.Status{State: svc.StopPending}
			return false, 0
		case svc.Interrogate:
			report <- status
		case svc.ParamChange:
			if s.load() != nil {
				return true, 2
			}
		}
	}
	return false, 0
}

func main() {
	if len(os.Args) == 2 && os.Args[1] == "--validate" {
		validate("windows")
		return
	}
	if len(os.Args) != 2 || !regexp.MustCompile(`^VakaVPN-[A-F0-9]{12}$`).MatchString(os.Args[1]) {
		os.Exit(2)
	}
	install, e := os.Executable()
	if e != nil {
		os.Exit(1)
	}
	// The service binary and the sibling per-user settings directory are installed
	// under Program Files. Unprivileged callers can only start/stop the service.
	home := filepath.Join(filepath.Dir(filepath.Dir(install)), "VakaVPN-Tunnels", os.Args[1])
	if e = svc.Run("VakaTraffic-"+os.Args[1], service{home}); e != nil {
		os.Exit(1)
	}
}
