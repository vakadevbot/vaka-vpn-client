//go:build windows

// SPDX-License-Identifier: GPL-3.0-only

package main

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"github.com/metacubex/mihomo/component/process"
	"github.com/tailscale/go-winio"
	"golang.org/x/sys/windows/registry"
	"net"
	"net/netip"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"time"
	"unsafe"

	"github.com/metacubex/mihomo/hub/executor"
	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/svc"
)

type service struct {
	home         string
	guard        *guard
	guardedIndex int
}

func (s *service) load() error {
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
	if e := apply(s.home, "windows", req, 0); e != nil {
		return e
	}
	if req.Policy.KillSwitch {
		nic, e := net.InterfaceByName("VakaVPN-Traffic")
		if e != nil {
			return e
		}
		if s.guard == nil || s.guardedIndex != nic.Index {
			next, e := installGuard(nic.Index)
			if e != nil {
				return e
			}
			s.guard.close()
			s.guard = next
			s.guardedIndex = nic.Index
		}
	} else {
		s.guard.close()
		s.guard = nil
	}
	sum := sha256.Sum256(b)
	ack := filepath.Join(s.home, "applied")
	if e := os.WriteFile(ack+".tmp", []byte(hex.EncodeToString(sum[:])), 0600); e != nil {
		return e
	}
	return os.Rename(ack+".tmp", ack)
}

// Match the TCP owner's executable to the local named-pipe client before answering.
func ownsProbe(c net.Conn, endpoint netip.AddrPort) bool {
	handle, ok := c.(interface{ Fd() uintptr })
	if !ok {
		return false
	}
	var pid uint32
	if windows.GetNamedPipeClientProcessId(windows.Handle(handle.Fd()), &pid) != nil {
		return false
	}
	caller, err := windows.OpenProcess(windows.PROCESS_QUERY_LIMITED_INFORMATION, false, pid)
	if err != nil {
		return false
	}
	defer windows.CloseHandle(caller)
	image := make([]uint16, 32768)
	length := uint32(len(image))
	if windows.QueryFullProcessImageName(caller, 0, &image[0], &length) != nil {
		return false
	}
	_, owner, err := process.FindProcessName(process.TCP, endpoint.Addr().Unmap(), int(endpoint.Port()))
	return err == nil && strings.EqualFold(owner, windows.UTF16ToString(image[:length]))
}

func (s *service) Execute(_ []string, controls <-chan svc.ChangeRequest, report chan<- svc.Status) (bool, uint32) {
	report <- svc.Status{State: svc.StartPending, WaitHint: 20000}
	if s.load() != nil {
		return true, 1
	}
	defer func() { s.guard.close(); executor.Shutdown() }()
	if listener, err := winio.ListenPipe(`\\.\pipe\VakaProbe-`+os.Args[1], &winio.PipeConfig{SecurityDescriptor: "D:P(D;;GA;;;NU)(A;;GA;;;SY)(A;;GRGW;;;IU)"}); err == nil {
		defer listener.Close()
		go watchProbePaths(listener, ownsProbe)
	}
	done := make(chan struct{})
	defer close(done)
	go func() {
		key, e := registry.OpenKey(registry.LOCAL_MACHINE, `SYSTEM\CurrentControlSet\Services\VakaTraffic-`+os.Args[1], registry.SET_VALUE)
		if e != nil {
			return
		}
		defer key.Close()
		defer key.SetQWordValue("VerifiedAt", 0)
		for {
			t := uint64(0)
			if probe() {
				t = uint64(time.Now().Unix())
			}
			key.SetQWordValue("VerifiedAt", t)
			select {
			case <-done:
				return
			case <-time.After(5 * time.Second):
			}
		}
	}()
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
			_ = s.load() // Retain the running TUN when an update fails validation.
		}
	}
	return false, 0
}

func main() {
	if len(os.Args) == 2 && os.Args[1] == "--probe" {
		os.Exit(deviceProbe())
	}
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
	if e = svc.Run("VakaTraffic-"+os.Args[1], &service{home: home}); e != nil {
		os.Exit(1)
	}
}
