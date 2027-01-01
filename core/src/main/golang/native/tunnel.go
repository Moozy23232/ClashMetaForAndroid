package main

//#include "bridge.h"
import "C"

import (
	"syscall"
	"unsafe"

	"cfa/native/app"
	"cfa/native/proxy"
	"cfa/native/tunnel"
)

//export queryTunnelState
func queryTunnelState() *C.char {
	mode := tunnel.QueryMode()

	response := &struct {
		Mode string `json:"mode"`
	}{mode}

	return marshalJson(response)
}

//export watchIdleRate
func watchIdleRate(completable unsafe.Pointer) C.uint64_t {
	return C.uint64_t(tunnel.WatchIdleRate(func(woke bool) {
		defer C.release_object(completable)
		if woke {
			C.complete(completable, nil)
		}
	}))
}

//export cancelIdleRate
func cancelIdleRate(id C.uint64_t) {
	tunnel.CancelIdleRate(uint64(id))
}

//export queryNow
func queryNow(upload, download *C.uint64_t) {
	up, down := tunnel.Now()

	*upload = C.uint64_t(up)
	*download = C.uint64_t(down)
}

//export queryTotal
func queryTotal(upload, download *C.uint64_t) {
	up, down := tunnel.Total()

	*upload = C.uint64_t(up)
	*download = C.uint64_t(down)
}

//export queryConnections
func queryConnections() *C.char {
	return marshalJson(tunnel.QueryConnections())
}

//export observeRequestOwners
func observeRequestOwners(enable C.int) {
	tunnel.ObserveOwners(enable != 0)
}

//export queryConnectionOwner
func queryConnectionOwner(id C.c_string) C.int {
	if app.PlatformVersion() < 29 || !rTunLock.TryLock() {
		return -1
	}
	t := rTun
	rTunLock.Unlock()
	if t == nil {
		return -1
	}
	return C.int(tunnel.ConnectionOwner(C.GoString(id), proxy.Owns, func(network, src, dst string) int {
		switch network {
		case "tcp":
			return t.querySocketUid(syscall.IPPROTO_TCP, src, dst)
		case "udp":
			return t.querySocketUid(syscall.IPPROTO_UDP, src, dst)
		}
		return -1
	}))
}

//export queryGroupNames
func queryGroupNames(excludeNotSelectable C.int) *C.char {
	return marshalJson(tunnel.QueryProxyGroupNames(excludeNotSelectable != 0))
}

//export queryGroup
func queryGroup(name C.c_string, sortMode C.c_string) *C.char {
	n := C.GoString(name)
	s := C.GoString(sortMode)

	mode := tunnel.Default

	switch s {
	case "Title":
		mode = tunnel.Title
	case "Delay":
		mode = tunnel.Delay
	}

	response := tunnel.QueryProxyGroup(n, mode, app.SubtitlePattern())

	if response == nil {
		return nil
	}

	return marshalJson(response)
}

//export healthCheck
func healthCheck(completable unsafe.Pointer, name, node C.c_string) {
	go func(group, target string) {
		defer C.release_object(completable)
		C.complete(completable, marshalString(tunnel.HealthCheck(group, target)))
	}(C.GoString(name), C.GoString(node))
}

//export healthCheckAll
func healthCheckAll() {
	tunnel.HealthCheckAll()
}

//export patchSelector
func patchSelector(selector, name C.c_string) C.int {
	s := C.GoString(selector)
	n := C.GoString(name)

	if tunnel.PatchSelector(s, n) {
		return 1
	}

	return 0
}

//export queryProviders
func queryProviders() *C.char {
	return marshalJson(tunnel.QueryProviders())
}

//export updateProvider
func updateProvider(completable unsafe.Pointer, pType C.c_string, name C.c_string) {
	go func(pType, name string) {
		C.complete(completable, marshalString(tunnel.UpdateProvider(pType, name)))

		C.release_object(completable)
	}(C.GoString(pType), C.GoString(name))
}

//export suspend
func suspend(suspended C.int) {
	tunnel.Suspend(suspended != 0)
}
