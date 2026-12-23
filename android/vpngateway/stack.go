// The sender terminates the receiver's TCP and UDP flows in a userspace IP
// stack. No changes are made to Android's routing tables or tethering rules.
package main

import (
	"context"
	"encoding/binary"
	"errors"
	"io"
	"net"
	"net/netip"
	"strconv"
	"time"

	"gvisor.dev/gvisor/pkg/buffer"
	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"
	"gvisor.dev/gvisor/pkg/tcpip/header"
	"gvisor.dev/gvisor/pkg/tcpip/link/channel"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv4"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv6"
	"gvisor.dev/gvisor/pkg/tcpip/stack"
	"gvisor.dev/gvisor/pkg/tcpip/transport/tcp"
	"gvisor.dev/gvisor/pkg/tcpip/transport/udp"
	"gvisor.dev/gvisor/pkg/waiter"
)

const mtu = 1280

var (
	client4   = netip.MustParseAddr("10.82.0.2")
	client6   = netip.MustParseAddr("fd42:455a::2")
	resolver  = netip.MustParseAddr("10.82.0.1")
	nonPublic = []netip.Prefix{
		netip.MustParsePrefix("0.0.0.0/8"), netip.MustParsePrefix("100.64.0.0/10"),
		netip.MustParsePrefix("192.0.0.0/24"), netip.MustParsePrefix("198.18.0.0/15"),
		netip.MustParsePrefix("240.0.0.0/4"), netip.MustParsePrefix("2001:db8::/32"),
	}
	global6 = netip.MustParsePrefix("2000::/3")
)

type policy struct {
	dns      netip.Addr
	v6       bool
	excluded []netip.Prefix
}

func (p policy) destination(ip netip.Addr, port uint16) string {
	if port == 0 || !ip.IsValid() || ip.Is4In6() {
		return ""
	}
	if ip == resolver && port == 53 {
		ip = p.dns
	} else {
		if !ip.IsGlobalUnicast() || ip.IsPrivate() || (ip.Is6() && !global6.Contains(ip)) {
			return ""
		}
		for _, block := range nonPublic {
			if block.Contains(ip) {
				return ""
			}
		}
	}
	if !ip.IsValid() || (ip.Is6() && !p.v6) {
		return ""
	}
	for _, block := range p.excluded {
		if block.Contains(ip) {
			return ""
		}
	}
	return net.JoinHostPort(ip.String(), strconv.Itoa(int(port)))
}

type dialFunc func(context.Context, string, string) (net.Conn, error)

// One stack per authenticated tunnel. All outbound connections use dial,
// which binds each new socket to the exact VPN network before connect.
func servePackets(parent context.Context, conn net.Conn, p policy, dial dialFunc) error {
	ctx, cancel := context.WithCancel(parent)
	link := channel.New(256, mtu, "")
	s := stack.New(stack.Options{
		NetworkProtocols:   []stack.NetworkProtocolFactory{ipv4.NewProtocol, ipv6.NewProtocol},
		TransportProtocols: []stack.TransportProtocolFactory{tcp.NewProtocol, udp.NewProtocol},
	})
	defer func() { cancel(); conn.Close(); s.Close(); link.Close(); s.Wait() }()
	if s.CreateNIC(1, link) != nil || s.SetPromiscuousMode(1, true) != nil || s.SetSpoofing(1, true) != nil {
		return errors.New("tunnel interface")
	}
	s.SetRouteTable([]tcpip.Route{{Destination: header.IPv4EmptySubnet, NIC: 1}, {Destination: header.IPv6EmptySubnet, NIC: 1}})
	slots := make(chan struct{}, 256)
	reserve := func(id stack.TransportEndpointID) string {
		ip, ok := netip.AddrFromSlice(id.LocalAddress.AsSlice())
		if !ok {
			return ""
		}
		dst := p.destination(ip, id.LocalPort)
		if dst == "" || ctx.Err() != nil {
			return ""
		}
		select {
		case slots <- struct{}{}:
			return dst
		default:
			return ""
		}
	}
	tf := tcp.NewForwarder(s, 0, 128, func(r *tcp.ForwarderRequest) {
		dst := reserve(r.ID())
		if dst == "" {
			r.Complete(true)
			return
		}
		defer func() { <-slots }()
		remote, err := dial(ctx, "tcp", dst)
		if err != nil {
			r.Complete(true)
			return
		}
		defer remote.Close()
		var w waiter.Queue
		ep, e := r.CreateEndpoint(&w)
		r.Complete(e != nil)
		if e != nil {
			return
		}
		local := gonet.NewTCPConn(&w, ep)
		defer local.Close()
		relay(ctx, local, remote, true)
	})
	uf := udp.NewForwarder(s, func(r *udp.ForwarderRequest) bool {
		dst := reserve(r.ID())
		if dst == "" {
			return false
		}
		var w waiter.Queue
		ep, e := r.CreateEndpoint(&w)
		if e != nil {
			<-slots
			return false
		}
		go func() {
			defer func() { <-slots }()
			local := gonet.NewUDPConn(&w, ep)
			defer local.Close()
			remote, err := dial(ctx, "udp", dst)
			if err != nil {
				return
			}
			defer remote.Close()
			relay(ctx, local, remote, false)
		}()
		return true
	})
	s.SetTransportProtocolHandler(tcp.ProtocolNumber, tf.HandlePacket)
	s.SetTransportProtocolHandler(udp.ProtocolNumber, uf.HandlePacket)
	// A zero length frame is a keepalive. Serialize it with outbound packets.
	output := make(chan []byte, 64)
	go func() {
		for {
			pkt := link.ReadContext(ctx)
			if pkt == nil {
				return
			}
			view := pkt.ToView()
			pkt.DecRef()
			frame := make([]byte, view.Size()+2)
			binary.BigEndian.PutUint16(frame, uint16(view.Size()))
			copy(frame[2:], view.AsSlice())
			view.Release()
			select {
			case output <- frame:
			case <-ctx.Done():
				return
			}
		}
	}()
	go func() {
		defer conn.Close()
		for {
			select {
			case <-ctx.Done():
				return
			case data := <-output:
				conn.SetWriteDeadline(time.Now().Add(20 * time.Second))
				if _, err := conn.Write(data); err != nil {
					return
				}
			}
		}
	}()
	var size [2]byte
	for {
		conn.SetReadDeadline(time.Now().Add(40 * time.Second))
		if _, err := io.ReadFull(conn, size[:]); err != nil {
			return err
		}
		n := binary.BigEndian.Uint16(size[:])
		if n == 0 {
			select {
			case output <- []byte{0, 0}:
			case <-ctx.Done():
				return ctx.Err()
			default:
				return errors.New("queue full")
			}
			continue
		}
		if n > mtu {
			return errors.New("invalid MTU")
		}
		data := make([]byte, n)
		if _, err := io.ReadFull(conn, data); err != nil {
			return err
		}
		var proto tcpip.NetworkProtocolNumber
		switch {
		case n >= 20 && data[0]>>4 == 4 && netip.AddrFrom4([4]byte(data[12:16])) == client4:
			proto = ipv4.ProtocolNumber
		case p.v6 && n >= 40 && data[0]>>4 == 6 && netip.AddrFrom16([16]byte(data[8:24])) == client6:
			proto = ipv6.ProtocolNumber
		default:
			continue
		}
		pkt := stack.NewPacketBuffer(stack.PacketBufferOptions{Payload: buffer.MakeWithData(data)})
		link.InjectInbound(proto, pkt)
		pkt.DecRef()
	}
}

func relay(ctx context.Context, a, b net.Conn, stream bool) {
	closeBoth := func() { a.Close(); b.Close() }
	stop := context.AfterFunc(ctx, closeBoth)
	defer stop()
	pump := func(dst, src net.Conn) {
		idle := 90 * time.Second
		capacity := 65535
		if stream {
			idle = 10 * time.Minute
			capacity = 16384
		}
		buf := make([]byte, capacity)
		for {
			src.SetReadDeadline(time.Now().Add(idle))
			n, err := src.Read(buf)
			if n > 0 {
				dst.SetDeadline(time.Now().Add(idle))
				if _, writeErr := dst.Write(buf[:n]); writeErr != nil {
					closeBoth()
					return
				}
			}
			if err != nil {
				if half, ok := dst.(interface{ CloseWrite() error }); ok && err == io.EOF && stream {
					half.CloseWrite()
				} else {
					closeBoth()
				}
				return
			}
		}
	}
	done := make(chan struct{})
	go func() { pump(a, b); close(done) }()
	pump(b, a)
	<-done
}

func main() {}
