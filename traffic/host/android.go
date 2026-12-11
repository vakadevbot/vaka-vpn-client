//go:build android

// SPDX-License-Identifier: GPL-3.0-only

package main

import (
	"bufio"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"os"
	"path/filepath"
	"strings"
	"syscall"
	"time"

	"github.com/metacubex/mihomo/component/dialer"
	"github.com/metacubex/mihomo/component/process"
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/hub/executor"
	"github.com/metacubex/mihomo/tunnel/statistic"
	"golang.org/x/sys/unix"
)

func control() (*net.UnixConn, error) {
	conn, err := net.DialTimeout("unix", "@"+os.Args[1], 3*time.Second)
	if err != nil {
		return nil, err
	}
	conn.SetDeadline(time.Now().Add(4 * time.Second))
	return conn.(*net.UnixConn), nil
}

func receiveTun() (int, error) {
	c, e := control()
	if e != nil {
		return -1, e
	}
	defer c.Close()
	if _, e = c.Write([]byte("tun\n")); e != nil {
		return -1, e
	}
	data, oob := make([]byte, 1), make([]byte, unix.CmsgSpace(4))
	n, nc, flags, _, e := c.ReadMsgUnix(data, oob)
	if e != nil {
		return -1, e
	}
	if n != 1 || data[0] != 1 || flags&unix.MSG_CTRUNC != 0 {
		return -1, errors.New("VPN descriptor missing")
	}
	messages, e := unix.ParseSocketControlMessage(oob[:nc])
	if e != nil || len(messages) != 1 {
		return -1, errors.New("VPN descriptor missing")
	}
	fds, e := unix.ParseUnixRights(&messages[0])
	if e != nil || len(fds) != 1 {
		return -1, errors.New("VPN descriptor missing")
	}
	unix.CloseOnExec(fds[0])
	return fds[0], nil
}

func protect(_, _ string, raw syscall.RawConn) error {
	c, e := control()
	if e != nil {
		return e
	}
	defer c.Close()
	var writeErr error
	if e = raw.Control(func(fd uintptr) { _, _, writeErr = c.WriteMsgUnix([]byte("protect\n"), unix.UnixRights(int(fd)), nil) }); e != nil {
		return e
	}
	if writeErr != nil {
		return writeErr
	}
	var ok [1]byte
	n, e := c.Read(ok[:])
	if e != nil || n != 1 || ok[0] != 1 {
		return errors.New("VPN socket protection failed")
	}
	return nil
}

func owner(m *C.Metadata) (string, error) {
	c, e := control()
	if e != nil {
		return "", e
	}
	defer c.Close()
	dst := m.RawDstAddr
	if dst == nil {
		return "", errors.New("unknown destination")
	}
	_, e = fmt.Fprintf(c, "owner %s %s %s\n", m.NetWork.String(), m.SourceAddrPort(), dst.String())
	if e != nil {
		return "", e
	}
	s, e := bufio.NewReader(c).ReadString('\n')
	if e != nil || strings.TrimSpace(s) != "LEGACY" {
		return strings.TrimSpace(s), e
	}
	// Android 8 and 9 expose the UID in /proc/net or INET_DIAG. Package
	// names still come from PackageManager, including non-launcher packages.
	uid, _, _ := process.FindProcessName(m.NetWork.String(), m.SrcIP, int(m.SrcPort))
	if uid == 0 {
		return "", errors.New("unknown app UID")
	}
	legacy, e := control()
	if e != nil {
		return "", e
	}
	defer legacy.Close()
	if _, e = fmt.Fprintf(legacy, "package %d\n", uid); e != nil {
		return "", e
	}
	name, e := bufio.NewReader(legacy).ReadString('\n')
	return strings.TrimSpace(name), e
}

func main() {
	if len(os.Args) == 2 && os.Args[1] == "--probe" {
		os.Exit(deviceProbe())
	}
	if len(os.Args) == 2 && os.Args[1] == "--validate" {
		validate("android")
		return
	}
	if len(os.Args) != 3 {
		os.Exit(2)
	}
	path := filepath.Join(os.Args[2], "probe-path.sock")
	_ = os.Remove(path)
	if listener, err := net.Listen("unix", path); err == nil {
		defer listener.Close()
		go watchProbePaths(listener, func(net.Conn, netip.AddrPort) bool { return true })
	}
	fd, e := receiveTun()
	if e != nil {
		os.Exit(1)
	}
	dialer.DefaultSocketHook = protect
	process.DefaultPackageNameResolver = owner
	reader := bufio.NewScanner(os.Stdin)
	reader.Buffer(make([]byte, 4096), 512*1024)
	for reader.Scan() {
		if reader.Text() == "probe" {
			up, down := statistic.DefaultManager.Total()
			fmt.Printf("BYTES %d %d\n", down, up)
			if probe() {
				fmt.Println("READY")
			} else {
				fmt.Println("FAILED")
			}
			continue
		}
		var req request
		if e := json.Unmarshal(reader.Bytes(), &req); e != nil || apply(os.Args[2], "android", req, fd) != nil {
			fmt.Println("FAILED")
			continue
		}
		fmt.Println("READY")
	}
	executor.Shutdown()
}
