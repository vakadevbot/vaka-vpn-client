// SPDX-License-Identifier: GPL-3.0-only
package main

import (
	"github.com/metacubex/mihomo/vakatraffic/winsys"
	"golang.org/x/sys/windows"
	"runtime"
	"syscall"
	"unsafe"
)

// Keep this WFP session independent of the upstream AmneziaWG peer. Windows
// may otherwise choose a physical adapter for an application-bound socket
// or a more specific LAN route even though the TUN owns the default routes.
type guard struct {
	session  uintptr
	sublayer windows.GUID
	scope    []winsys.FWPM_FILTER_CONDITION0
}

func (g *guard) close() {
	if g != nil && g.session != 0 {
		winsys.FwpmEngineClose0(g.session)
		g.session = 0
	}
}

func (g *guard) filter(layer windows.GUID, action uint32, priority uintptr, name string, conditions ...winsys.FWPM_FILTER_CONDITION0) error {
	if action == winsys.FWP_ACTION_BLOCK {
		conditions = append(conditions, g.scope...)
	}
	f := winsys.FWPM_FILTER0{LayerKey: layer, SubLayerKey: g.sublayer, DisplayData: winsys.CreateDisplayData("VakaVPN", name)}
	if action == winsys.FWP_ACTION_BLOCK {
		f.Flags = winsys.FWPM_FILTER_FLAG_CLEAR_ACTION_RIGHT
	}
	f.Action.Type = action
	f.Weight.Type = winsys.FWP_UINT8
	f.Weight.Value = priority
	if len(conditions) > 0 {
		f.NumFilterConditions = uint32(len(conditions))
		f.FilterCondition = &conditions[0]
	}
	var id uint64
	e := winsys.FwpmFilterAdd0(g.session, &f, 0, &id)
	runtime.KeepAlive(conditions)
	return e
}

func condition(key windows.GUID, kind uint32, value uintptr) winsys.FWPM_FILTER_CONDITION0 {
	return winsys.FWPM_FILTER_CONDITION0{FieldKey: key, MatchType: winsys.FWP_MATCH_EQUAL, ConditionValue: winsys.FWP_CONDITION_VALUE0{Type: kind, Value: value}}
}

var (
	wfp               = windows.NewLazySystemDLL("fwpuclnt.dll")
	beginTransaction  = wfp.NewProc("FwpmTransactionBegin0")
	commitTransaction = wfp.NewProc("FwpmTransactionCommit0")
	convertIndex      = windows.NewLazySystemDLL("iphlpapi.dll").NewProc("ConvertInterfaceIndexToLuid")
	localInterface    = windows.GUID{Data1: 0x4cd62a49, Data2: 0x59c3, Data3: 0x4969, Data4: [8]byte{0xb7, 0xf3, 0xbd, 0xa5, 0xd3, 0x28, 0x90, 0xa4}}
	connectionFlags   = windows.GUID{Data1: 0x632ce23b, Data2: 0x5167, Data3: 0x435c, Data4: [8]byte{0x86, 0xd7, 0xe9, 0x03, 0x68, 0x4a, 0xa8, 0x0c}}
)

func installGuard(tunIndex int, scope ...winsys.FWPM_FILTER_CONDITION0) (*guard, error) {
	g := &guard{scope: scope}
	session := winsys.FWPM_SESSION0{Flags: winsys.FWPM_SESSION_FLAG_DYNAMIC}
	if err := winsys.FwpmEngineOpen0(nil, winsys.RPC_C_AUTHN_DEFAULT, nil, &session, unsafe.Pointer(&g.session)); err != nil {
		return nil, err
	}
	success := false
	defer func() {
		if !success {
			g.close()
		}
	}()
	if code, _, _ := beginTransaction.Call(g.session, 0); code != 0 {
		return nil, syscall.Errno(code)
	}
	var err error
	if g.sublayer, err = windows.GenerateGUID(); err != nil {
		return nil, err
	}
	layer := winsys.FWPM_SUBLAYER0{SubLayerKey: g.sublayer, Weight: 0xffff, DisplayData: winsys.CreateDisplayData("VakaVPN", "Kill Switch")}
	if err = winsys.FwpmSubLayerAdd0(g.session, &layer, 0); err != nil {
		return nil, err
	}
	app, err := winsys.GetCurrentProcessAppID()
	if err != nil {
		return nil, err
	}
	defer winsys.FwpmFreeMemory0(unsafe.Pointer(&app))
	var luid uint64
	if tunIndex > 0 {
		if code, _, _ := convertIndex.Call(uintptr(tunIndex), uintptr(unsafe.Pointer(&luid))); code != 0 {
			return nil, syscall.Errno(code)
		}
	}
	for _, family := range []windows.GUID{winsys.FWPM_LAYER_ALE_AUTH_CONNECT_V4, winsys.FWPM_LAYER_ALE_AUTH_CONNECT_V6} {
		if err = g.filter(family, winsys.FWP_ACTION_PERMIT, 15, "VPN transport and direct exceptions", condition(winsys.FWPM_CONDITION_ALE_APP_ID, winsys.FWP_BYTE_BLOB_TYPE, uintptr(unsafe.Pointer(app)))); err != nil {
			return nil, err
		}
		loopback := condition(connectionFlags, winsys.FWP_UINT32, 1)
		loopback.MatchType = winsys.FWP_MATCH_FLAGS_ALL_SET
		if err = g.filter(family, winsys.FWP_ACTION_PERMIT, 14, "Local loopback", loopback); err != nil {
			return nil, err
		}
		if tunIndex > 0 {
			if err = g.filter(family, winsys.FWP_ACTION_PERMIT, 14, "VPN interface", condition(localInterface, winsys.FWP_UINT64, uintptr(unsafe.Pointer(&luid)))); err != nil {
				return nil, err
			}
		}
		// Permit only DHCP port pairs (v4 68 -> 67, v6 546 -> 547).
		local, remote := uintptr(68), uintptr(67)
		if family == winsys.FWPM_LAYER_ALE_AUTH_CONNECT_V6 {
			local, remote = 546, 547
		}
		localPort := windows.GUID{Data1: 0x0c1ba1af, Data2: 0x5765, Data3: 0x453f, Data4: [8]byte{0xaf, 0x22, 0xa8, 0xf7, 0x91, 0xac, 0x77, 0x5b}}
		if err = g.filter(family, winsys.FWP_ACTION_PERMIT, 13, "Network address assignment",
			condition(winsys.FWPM_CONDITION_IP_PROTOCOL, winsys.FWP_UINT8, 17), condition(localPort, winsys.FWP_UINT16, local), condition(winsys.FWPM_CONDITION_IP_REMOTE_PORT, winsys.FWP_UINT16, remote)); err != nil {
			return nil, err
		}
		if err = g.filter(family, winsys.FWP_ACTION_BLOCK, 1, "Prevent physical network fallback"); err != nil {
			return nil, err
		}
	}
	runtime.KeepAlive(&luid)
	if code, _, _ := commitTransaction.Call(g.session); code != 0 {
		return nil, syscall.Errno(code)
	}
	success = true
	return g, nil
}
