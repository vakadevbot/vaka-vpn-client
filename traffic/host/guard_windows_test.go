// SPDX-License-Identifier: GPL-3.0-only
package main

import (
	"errors"
	"fmt"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
	"time"

	"github.com/metacubex/mihomo/vakatraffic/winsys"
	"golang.org/x/sys/windows"
)

// Launch the network probe as a distinct executable, outside the VPN service
// exemption. Scope the CI block to the probe's source port to isolate the runner.
func TestPhysicalBindingDuringOutage(t *testing.T) {
	if remote := os.Getenv("VAKA_TEST_REMOTE"); remote != "" {
		local, err := net.ResolveTCPAddr("tcp4", os.Getenv("VAKA_TEST_LOCAL"))
		if err != nil {
			t.Fatal(err)
		}
		d := net.Dialer{LocalAddr: local, Timeout: 5 * time.Second}
		conn, err := d.Dial("tcp4", remote)
		if errors.Is(err, windows.WSAEACCES) {
			fmt.Println("WFP-DENIED")
			return
		}
		if err != nil {
			t.Fatal(err)
		}
		conn.(*net.TCPConn).SetLinger(0)
		conn.Close()
		fmt.Println("TCP-OPEN")
		return
	}
	image, e := os.Executable()
	if e != nil {
		t.Fatal(e)
	}
	data, e := os.ReadFile(image)
	if e != nil {
		t.Fatal(e)
	}
	exe := filepath.Join(t.TempDir(), "traffic-probe.exe")
	if e = os.WriteFile(exe, data, 0700); e != nil {
		t.Fatal(e)
	}
	ip, e := net.ResolveTCPAddr("tcp4", "api.github.com:443")
	if e != nil {
		t.Fatal(e)
	}
	physical, e := net.DialUDP("udp4", nil, &net.UDPAddr{IP: ip.IP, Port: ip.Port})
	if e != nil {
		t.Fatal(e)
	}
	source := physical.LocalAddr().(*net.UDPAddr).IP
	physical.Close()
	if source.IsLoopback() || ip.IP.IsLoopback() {
		t.Fatal("missing external control interface")
	}
	reserve, e := net.ListenTCP("tcp4", &net.TCPAddr{IP: source})
	if e != nil {
		t.Fatal(e)
	}
	port := strconv.Itoa(reserve.Addr().(*net.TCPAddr).Port)
	reserve.Close()
	probe := func(src, dst, result string) {
		cmd := exec.Command(exe, "-test.run=^TestPhysicalBindingDuringOutage$", "-test.v")
		cmd.Env = append(os.Environ(), "VAKA_TEST_REMOTE="+dst, "VAKA_TEST_LOCAL="+net.JoinHostPort(src, port))
		out, err := cmd.CombinedOutput()
		if err != nil || !strings.Contains(string(out), result) {
			t.Fatalf("probe %s expected %s: %s (%v)", dst, result, out, err)
		}
	}
	probe(source.String(), ip.String(), "TCP-OPEN")
	listener, e := net.Listen("tcp4", "127.0.0.1:0")
	if e != nil {
		t.Fatal(e)
	}
	defer listener.Close()
	n, _ := strconv.Atoi(port)
	layer, e := installGuard(-1, condition(winsys.FWPM_CONDITION_IP_LOCAL_PORT, winsys.FWP_UINT16, uintptr(n)))
	if e != nil {
		t.Fatal(e)
	}
	defer layer.close()
	probe(source.String(), ip.String(), "WFP-DENIED")
	probe("127.0.0.1", listener.Addr().String(), "TCP-OPEN")
	layer.close()
	probe(source.String(), ip.String(), "TCP-OPEN")
}
