package main

import (
	"context"
	"crypto/tls"
	"crypto/x509"
	"encoding/binary"
	"encoding/json"
	"io"
	"net"
	"net/netip"
	"testing"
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
)

func TestDestinationPolicy(t *testing.T) {
	p := policy{dns: netip.MustParseAddr("10.55.1.1"), excluded: []netip.Prefix{netip.MustParsePrefix("9.0.0.0/8")}}
	for _, ip := range []string{"127.0.0.1", "169.254.169.254", "10.55.1.1", "100.64.1.1", "9.9.9.9", "192.168.3.1", "::1", "fc00::1", "::ffff:8.8.8.8", "2606:4700:4700::1111"} {
		if p.destination(netip.MustParseAddr(ip), 443) != "" {
			t.Errorf("accepted %s", ip)
		}
	}
	if p.destination(resolver, 53) != "10.55.1.1:53" || p.destination(resolver, 80) != "" {
		t.Fatal("DNS mapping")
	}
}

// Use an independent client IP stack, the actual TLS listener and a local
// echo dialer. No test packet reaches an external host.
func TestTunnel(t *testing.T) {
	ctx, cancel := context.WithTimeout(context.Background(), 12*time.Second)
	defer cancel()
	loopback := netip.MustParseAddr("127.0.0.1")
	p := policy{dns: netip.MustParseAddr("10.55.1.1"), v6: true}
	finished := make(chan struct{})
	dialed := make(chan string, 10)
	dial := func(ctx context.Context, network, dst string) (net.Conn, error) {
		dialed <- network + " " + dst
		a, b := net.Pipe()
		go func() { defer b.Close(); io.Copy(b, b) }()
		return a, nil
	}
	connected := make(chan struct{})
	encoded, err := listen(ctx, loopback, loopback, p, dial, func() { close(connected) }, func() { close(finished) })
	if err != nil {
		t.Fatal(err)
	}
	var offer offer
	if err = json.Unmarshal(encoded, &offer); err != nil {
		t.Fatal(err)
	}
	cert, err := x509.ParseCertificate(offer.Cert)
	if err != nil {
		t.Fatal(err)
	}
	pool := x509.NewCertPool()
	pool.AddCert(cert)
	connect := func(token []byte) (net.Conn, error) {
		c, e := tls.Dial("tcp", netip.AddrPortFrom(loopback, uint16(offer.Port)).String(), &tls.Config{RootCAs: pool, MinVersion: tls.VersionTLS13})
		if e != nil {
			return nil, e
		}
		c.SetDeadline(time.Now().Add(10 * time.Second))
		if _, e = c.Write(token); e != nil {
			c.Close()
			return nil, e
		}
		var ack [1]byte
		if _, e = io.ReadFull(c, ack[:]); e != nil {
			c.Close()
			return nil, e
		}
		if ack[0] != 1 {
			t.Fatal("bad ack")
		}
		return c, nil
	}
	if c, e := connect(make([]byte, 32)); e == nil {
		c.Close()
		t.Fatal("wrong client accepted")
	}
	select {
	case <-connected:
		t.Fatal("unauthenticated session reported as online")
	default:
	}
	c, err := connect(offer.Token)
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	select {
	case <-connected:
	case <-time.After(2 * time.Second):
		t.Fatal("missing authenticated session notification")
	}
	if _, err = c.Write([]byte{0, 0}); err != nil {
		t.Fatal(err)
	}
	var heartbeat [2]byte
	if _, err = io.ReadFull(c, heartbeat[:]); err != nil || heartbeat != [2]byte{} {
		t.Fatal("heartbeat", err)
	}

	link := channel.New(256, mtu, "")
	s := stack.New(stack.Options{
		NetworkProtocols:   []stack.NetworkProtocolFactory{ipv4.NewProtocol, ipv6.NewProtocol},
		TransportProtocols: []stack.TransportProtocolFactory{tcp.NewProtocol, udp.NewProtocol},
	})
	defer func() { s.Close(); link.Close(); s.Wait() }()
	if s.CreateNIC(1, link) != nil {
		t.Fatal("NIC")
	}
	for _, ip := range []netip.Addr{client4, client6} {
		proto := ipv4.ProtocolNumber
		if ip.Is6() {
			proto = ipv6.ProtocolNumber
		}
		if e := s.AddProtocolAddress(1, tcpip.ProtocolAddress{Protocol: proto, AddressWithPrefix: tcpip.AddrFromSlice(ip.AsSlice()).WithPrefix()}, stack.AddressProperties{}); e != nil {
			t.Fatal(e)
		}
	}
	s.SetRouteTable([]tcpip.Route{{Destination: header.IPv4EmptySubnet, NIC: 1}, {Destination: header.IPv6EmptySubnet, NIC: 1}})
	go func() {
		for {
			pkt := link.ReadContext(ctx)
			if pkt == nil {
				return
			}
			view := pkt.ToView()
			pkt.DecRef()
			frame := binary.BigEndian.AppendUint16(nil, uint16(view.Size()))
			frame = append(frame, view.AsSlice()...)
			view.Release()
			if _, err := c.Write(frame); err != nil {
				return
			}
		}
	}()
	go func() {
		for {
			var n uint16
			if binary.Read(c, binary.BigEndian, &n) != nil || n < 20 {
				return
			}
			data := make([]byte, n)
			if _, err := io.ReadFull(c, data); err != nil {
				return
			}
			proto := ipv4.ProtocolNumber
			if data[0]>>4 == 6 {
				proto = ipv6.ProtocolNumber
			}
			pkt := stack.NewPacketBuffer(stack.PacketBufferOptions{Payload: buffer.MakeWithData(data)})
			link.InjectInbound(proto, pkt)
			pkt.DecRef()
		}
	}()
	for _, tc := range []struct {
		network, host string
		port          uint16
		want          string
	}{
		{"udp", "10.82.0.1", 53, "udp 10.55.1.1:53"},
		{"tcp", "1.1.1.1", 443, "tcp 1.1.1.1:443"},
		{"udp", "2606:4700:4700::1111", 443, "udp [2606:4700:4700::1111]:443"},
		{"tcp", "2606:4700:4700::1111", 80, "tcp [2606:4700:4700::1111]:80"},
	} {
		ip := netip.MustParseAddr(tc.host)
		addr := tcpip.FullAddress{NIC: 1, Addr: tcpip.AddrFromSlice(ip.AsSlice()), Port: tc.port}
		proto := ipv4.ProtocolNumber
		if ip.Is6() {
			proto = ipv6.ProtocolNumber
		}
		var flow net.Conn
		if tc.network == "udp" {
			flow, err = gonet.DialUDP(s, nil, &addr, proto)
		} else {
			flow, err = gonet.DialContextTCP(ctx, s, addr, proto)
		}
		if err != nil {
			t.Fatal(tc, err)
		}
		flow.SetDeadline(time.Now().Add(3 * time.Second))
		if _, err = flow.Write([]byte("test")); err != nil {
			t.Fatal(tc, err)
		}
		got := make([]byte, 4)
		if _, err = io.ReadFull(flow, got); err != nil || string(got) != "test" {
			t.Fatal(tc, err, string(got))
		}
		flow.Close()
		if got := <-dialed; got != tc.want {
			t.Fatal(got, tc.want)
		}
	}
	cancel()
	select {
	case <-finished:
	case <-time.After(2 * time.Second):
		t.Fatal("tunnel did not stop")
	}
}
