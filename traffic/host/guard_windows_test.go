// SPDX-License-Identifier: GPL-3.0-only
package main

import (
	"fmt"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
	"path/filepath"
	"testing"
	"time"
	"unsafe"

	"github.com/metacubex/mihomo/vakatraffic/winsys"
	"golang.org/x/sys/windows"
)

// Narrow the production filters to a disposable copy of curl. The GitHub
// runner's own networking and any other tunnels on the machine stay usable.
func TestPhysicalBindingDuringOutage(t *testing.T) {
	system, e := windows.GetSystemDirectory()
	if e != nil {
		t.Fatal(e)
	}
	dir := t.TempDir()
	exe := filepath.Join(dir, "traffic-probe.exe")
	image, e := os.ReadFile(filepath.Join(system, "curl.exe"))
	if e != nil {
		t.Fatal(e)
	}
	if e = os.WriteFile(exe, image, 0700); e != nil {
		t.Fatal(e)
	}
	ptr, e := windows.UTF16PtrFromString(exe)
	if e != nil {
		t.Fatal(e)
	}
	var id *winsys.FWP_BYTE_BLOB
	if e = winsys.FwpmGetAppIdFromFileName0(ptr, unsafe.Pointer(&id)); e != nil {
		t.Fatal(e)
	}
	defer winsys.FwpmFreeMemory0(unsafe.Pointer(&id))
	addr, e := net.LookupIP("api.github.com")
	if e != nil {
		t.Fatal(e)
	}
	var ip string
	for _, a := range addr {
		if a.To4() != nil {
			ip = a.String()
			break
		}
	}
	if ip == "" {
		t.Fatal("no IPv4 for connectivity control")
	}
	physical, e := net.DialUDP("udp4", nil, &net.UDPAddr{IP: net.ParseIP(ip), Port: 443})
	if e != nil {
		t.Fatal(e)
	}
	local := physical.LocalAddr().(*net.UDPAddr).IP
	physical.Close()
	if local.IsLoopback() || net.ParseIP(ip).IsLoopback() {
		t.Fatal("missing external control interface")
	}
	probe := func(url string) bool {
		args := []string{"--disable", "--silent", "--show-error", "--output", "NUL", "--noproxy", "*", "--max-time", "5", "--write-out", "%{local_ip} -> %{remote_ip}: %{http_code}"}
		if url == "https://api.github.com/zen" {
			args = append(args, "--interface", local.String(), "--resolve", fmt.Sprintf("api.github.com:443:%s", ip))
		}
		output, err := exec.Command(exe, append(args, url)...).CombinedOutput()
		t.Logf("probe: %s (%v)", output, err)
		return err == nil
	}
	const external = "https://api.github.com/zen"
	if !probe(external) {
		t.Fatal("physical control did not connect before enabling protection")
	}
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) { w.WriteHeader(204) }))
	defer server.Close()
	layer, e := installGuard(-1, condition(winsys.FWPM_CONDITION_ALE_APP_ID, winsys.FWP_BYTE_BLOB_TYPE, uintptr(unsafe.Pointer(id))))
	if e != nil {
		t.Fatal(e)
	}
	defer layer.close()
	if probe(external) {
		t.Fatal("a protected socket opened on the physical adapter")
	}
	if !probe(server.URL) {
		t.Fatal("loopback exception unavailable")
	}
	layer.close()
	deadline := time.Now().Add(10 * time.Second)
	for !probe(external) {
		if time.Now().After(deadline) {
			t.Fatal("control did not recover after user disconnect")
		}
	}
}
