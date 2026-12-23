package main

/*
#cgo LDFLAGS: -landroid
#include <android/multinetwork.h>
*/
import "C"

import (
	"context"
	"errors"
	"net"
	"net/netip"
	"strings"
	"sync"
	"syscall"
	"time"
	"unsafe"
)

func vpnDial(handle C.longlong) dialFunc {
	d := &net.Dialer{Timeout: 12 * time.Second, Control: func(network, address string, c syscall.RawConn) error {
		var bound bool
		err := c.Control(func(fd uintptr) {
			bound = handle != 0 && C.android_setsocknetwork(C.net_handle_t(handle), C.int(fd)) == 0
		})
		if err != nil {
			return err
		}
		if !bound {
			return errors.New("VPN unavailable")
		}
		return nil
	}}
	return d.DialContext
}

var gateway struct {
	sync.Mutex
	serial    int32
	cancel    context.CancelFunc
	connected bool
}

//export OpenGateway
func OpenGateway(handle C.longlong, local, peer, dns, blocked *C.char, v6 C.int, out *C.char, length C.int) C.int {
	gateway.Lock()
	defer gateway.Unlock()
	a, e1 := netip.ParseAddr(C.GoString(local))
	b, e2 := netip.ParseAddr(C.GoString(peer))
	d, e3 := netip.ParseAddr(C.GoString(dns))
	if e1 != nil || e2 != nil || e3 != nil || !a.Is4() || !b.Is4() || a == b || handle == 0 || out == nil {
		return 0
	}
	p := policy{dns: d, v6: v6 == 1}
	for _, txt := range strings.Fields(C.GoString(blocked)) {
		block, err := netip.ParsePrefix(txt)
		if err != nil {
			return 0
		}
		p.excluded = append(p.excluded, block)
	}
	if gateway.cancel != nil {
		gateway.cancel()
	}
	gateway.serial++
	id := gateway.serial
	ctx, cancel := context.WithCancel(context.Background())
	gateway.cancel = cancel
	gateway.connected = false
	encoded, err := listen(ctx, a, b, p, vpnDial(handle), func() {
		gateway.Lock()
		defer gateway.Unlock()
		if gateway.serial == id && gateway.cancel != nil {
			gateway.connected = true
		}
	}, func() { CloseGateway(C.int(id)) })
	if err != nil || len(encoded) >= int(length) {
		cancel()
		gateway.cancel = nil
		return 0
	}
	target := unsafe.Slice((*byte)(unsafe.Pointer(out)), int(length))
	copy(target, encoded)
	target[len(encoded)] = 0
	return C.int(id)
}

//export GatewayAlive
func GatewayAlive(id C.int) C.int {
	gateway.Lock()
	defer gateway.Unlock()
	if gateway.serial == int32(id) && gateway.cancel != nil {
		return 1
	}
	return 0
}

//export GatewayConnected
func GatewayConnected(id C.int) C.int {
	gateway.Lock()
	defer gateway.Unlock()
	if gateway.serial == int32(id) && gateway.cancel != nil && gateway.connected {
		return 1
	}
	return 0
}

//export CloseGateway
func CloseGateway(id C.int) {
	gateway.Lock()
	defer gateway.Unlock()
	if gateway.serial == int32(id) && gateway.cancel != nil {
		gateway.cancel()
		gateway.cancel = nil
	}
}
