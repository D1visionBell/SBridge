package main

import (
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/subtle"
	"crypto/tls"
	"crypto/x509"
	"encoding/json"
	"io"
	"math/big"
	"net"
	"net/netip"
	"time"
)

// The paired, encrypted control link carries the ephemeral certificate and
// one-use client credential. Neither is saved to a VPN profile or log.
type offer struct {
	Port  int    `json:"port"`
	Cert  []byte `json:"cert"`
	Token []byte `json:"token"`
}

func listen(ctx context.Context, local, peer netip.Addr, p policy, dial dialFunc, connected, done func()) ([]byte, error) {
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		return nil, err
	}
	now := time.Now()
	cert := &x509.Certificate{
		SerialNumber: big.NewInt(1), NotBefore: now.Add(-24 * time.Hour), NotAfter: now.Add(24 * time.Hour),
		IPAddresses: []net.IP{local.AsSlice()}, KeyUsage: x509.KeyUsageDigitalSignature,
		ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
	}
	der, err := x509.CreateCertificate(rand.Reader, cert, cert, &key.PublicKey, key)
	if err != nil {
		return nil, err
	}
	config := &tls.Config{MinVersion: tls.VersionTLS13, SessionTicketsDisabled: true, Certificates: []tls.Certificate{{Certificate: [][]byte{der}, PrivateKey: key}}}
	token := make([]byte, 32)
	rand.Read(token)
	server, err := net.ListenTCP("tcp4", &net.TCPAddr{IP: local.AsSlice()})
	if err != nil {
		return nil, err
	}
	encoded, err := json.Marshal(offer{server.Addr().(*net.TCPAddr).Port, der, token})
	if err != nil {
		server.Close()
		return nil, err
	}
	go func() {
		defer done()
		defer server.Close()
		stop := context.AfterFunc(ctx, func() { server.Close() })
		defer stop()
		server.SetDeadline(time.Now().Add(60 * time.Second))
		for {
			raw, err := server.AcceptTCP()
			if err != nil {
				return
			}
			if raw.RemoteAddr().(*net.TCPAddr).AddrPort().Addr().Unmap() != peer {
				raw.Close()
				continue
			}
			c := tls.Server(raw, config)
			halt := context.AfterFunc(ctx, func() { raw.Close() })
			c.SetDeadline(time.Now().Add(8 * time.Second))
			auth := make([]byte, len(token))
			if _, err := io.ReadFull(c, auth); err != nil || subtle.ConstantTimeCompare(auth, token) != 1 {
				halt()
				raw.Close()
				continue
			}
			server.Close()
			defer halt()
			defer raw.Close()
			if _, err := c.Write([]byte{1}); err == nil {
				connected()
				servePackets(ctx, c, p, dial)
			}
			return
		}
	}()
	return encoded, nil
}
