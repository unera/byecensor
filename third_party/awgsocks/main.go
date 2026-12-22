// awgsocks: AmneziaWG client that serves a local SOCKS5 proxy.
//
// The tunnel is the same amneziawg-go device the Amnezia app uses, but its packets go to a
// userspace TCP/IP stack (amneziawg-go/tun/netstack) instead of a kernel TUN device. That gives
// DialContext/ListenUDP to hand to a SOCKS5 server, so the proxy can sit on 127.0.0.1 like mieru,
// naive and sing-box do — no VpnService, no tun descriptor.
package main

import (
	"bufio"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"net"
	"net/netip"
	"os"
	"os/signal"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"

	"github.com/amnezia-vpn/amneziawg-go/v3/conn"
	"github.com/amnezia-vpn/amneziawg-go/v3/device"
	"github.com/amnezia-vpn/amneziawg-go/v3/tun/netstack"
)

type Config struct {
	Listen        string   `json:"listen"`
	User          string   `json:"user"`
	Password      string   `json:"password"`
	Addresses     []string `json:"addresses"`
	DNS           []string `json:"dns"`
	MTU           int      `json:"mtu"`
	PrivateKey    string   `json:"private_key"`
	PeerPublicKey string   `json:"peer_public_key"`
	Endpoint      string   `json:"endpoint"`
	AllowedIPs    []string `json:"allowed_ips"`
	Keepalive     int      `json:"keepalive"`
	Jc            int      `json:"jc"`
	Jmin          int      `json:"jmin"`
	Jmax          int      `json:"jmax"`
	S1            int      `json:"s1"`
	S2            int      `json:"s2"`
	S3            int      `json:"s3"`
	S4            int      `json:"s4"`
	H1            uint32   `json:"h1"`
	H2            uint32   `json:"h2"`
	H3            uint32   `json:"h3"`
	H4            uint32   `json:"h4"`
	I1            string   `json:"i1"`
	I2            string   `json:"i2"`
	I3            string   `json:"i3"`
	I4            string   `json:"i4"`
	I5            string   `json:"i5"`
}

func (c *Config) uapi() string {
	var b strings.Builder
	fmt.Fprintf(&b, "private_key=%s\n", c.PrivateKey)
	if c.Jc > 0 {
		fmt.Fprintf(&b, "jc=%d\n", c.Jc)
	}
	if c.Jmin > 0 {
		fmt.Fprintf(&b, "jmin=%d\n", c.Jmin)
	}
	if c.Jmax > 0 {
		fmt.Fprintf(&b, "jmax=%d\n", c.Jmax)
	}
	for _, kv := range []struct {
		k string
		v int
	}{{"s1", c.S1}, {"s2", c.S2}, {"s3", c.S3}, {"s4", c.S4}} {
		if kv.v > 0 {
			fmt.Fprintf(&b, "%s=%d\n", kv.k, kv.v)
		}
	}
	for _, kv := range []struct {
		k string
		v uint32
	}{{"h1", c.H1}, {"h2", c.H2}, {"h3", c.H3}, {"h4", c.H4}} {
		if kv.v != 0 {
			fmt.Fprintf(&b, "%s=%d\n", kv.k, kv.v)
		}
	}
	for _, kv := range []struct{ k, v string }{
		{"i1", c.I1}, {"i2", c.I2}, {"i3", c.I3}, {"i4", c.I4}, {"i5", c.I5},
	} {
		if kv.v != "" {
			fmt.Fprintf(&b, "%s=%s\n", kv.k, kv.v)
		}
	}
	fmt.Fprintf(&b, "public_key=%s\n", c.PeerPublicKey)
	fmt.Fprintf(&b, "endpoint=%s\n", c.Endpoint)
	for _, ip := range c.AllowedIPs {
		fmt.Fprintf(&b, "allowed_ip=%s\n", ip)
	}
	if c.Keepalive > 0 {
		fmt.Fprintf(&b, "persistent_keepalive_interval=%d\n", c.Keepalive)
	}
	return b.String()
}

func preferV4Addrs(addrs []netip.Addr) []netip.Addr {
	var v4, v6 []netip.Addr
	for _, a := range addrs {
		if a.Is4() {
			v4 = append(v4, a)
		} else {
			v6 = append(v6, a)
		}
	}
	return append(v4, v6...)
}

func preferV4Hosts(addrs []string) []string {
	var v4, v6 []string
	for _, a := range addrs {
		if ip := net.ParseIP(a); ip != nil && ip.To4() != nil {
			v4 = append(v4, a)
		} else {
			v6 = append(v6, a)
		}
	}
	return append(v4, v6...)
}

// halfCloseWrite passes the EOF on to the other side without tearing the whole connection down.
func halfCloseWrite(c net.Conn) {
	if cw, ok := c.(interface{ CloseWrite() error }); ok {
		_ = cw.CloseWrite()
	} else {
		_ = c.Close()
	}
}

type udpFlow interface {
	Read([]byte) (int, error)
	Write([]byte) (int, error)
	Close() error
}

type proxy struct {
	tnet *netstack.Net
	user string
	pass string
}

func main() {
	if len(os.Args) < 2 {
		fmt.Fprintf(os.Stderr, "usage: %s config.json\n", os.Args[0])
		os.Exit(2)
	}
	raw, err := os.ReadFile(os.Args[1])
	if err != nil {
		log.Fatalf("config: %v", err)
	}
	var cfg Config
	if err := json.Unmarshal(raw, &cfg); err != nil {
		log.Fatalf("config: %v", err)
	}
	if cfg.MTU <= 0 {
		cfg.MTU = 1420
	}
	var addrs, dns []netip.Addr
	for _, a := range cfg.Addresses {
		p, err := netip.ParsePrefix(a)
		if err != nil {
			log.Fatalf("address %q: %v", a, err)
		}
		addrs = append(addrs, p.Addr())
	}
	for _, d := range cfg.DNS {
		ip, err := netip.ParseAddr(d)
		if err != nil {
			log.Fatalf("dns %q: %v", d, err)
		}
		dns = append(dns, ip)
	}
	if len(addrs) == 0 {
		log.Fatalf("no addresses in config")
	}
	if cfg.User == "" || cfg.Password == "" {
		log.Fatalf("user/password must not be empty")
	}
	// The netstack routes only to the address families it has; IPv4 goes first so a config with
	// both an IPv4 and an IPv6 address does not try an unroutable AAAA first.
	addrs = preferV4Addrs(addrs)
	tun, tnet, err := netstack.CreateNetTUN(addrs, dns, cfg.MTU)
	if err != nil {
		log.Fatalf("netstack: %v", err)
	}
	dev := device.NewDevice(tun, conn.NewDefaultBind(), device.NewLogger(device.LogLevelError, "awg: "))
	if err := dev.IpcSet(cfg.uapi()); err != nil {
		log.Fatalf("uapi: %v", err)
	}
	if err := dev.Up(); err != nil {
		log.Fatalf("up: %v", err)
	}
	log.Printf("amneziawg device up, endpoint %s, socks on %s", cfg.Endpoint, cfg.Listen)

	p := &proxy{tnet: tnet, user: cfg.User, pass: cfg.Password}
	ln, err := net.Listen("tcp", cfg.Listen)
	if err != nil {
		log.Fatalf("listen: %v", err)
	}
	go p.serve(ln)

	sig := make(chan os.Signal, 1)
	signal.Notify(sig, syscall.SIGINT, syscall.SIGTERM)
	<-sig
	ln.Close()
	dev.Close()
}

func (p *proxy) serve(ln net.Listener) {
	for {
		c, err := ln.Accept()
		if err != nil {
			return
		}
		go p.handle(c)
	}
}

func (p *proxy) handle(c net.Conn) {
	defer c.Close()
	_ = c.SetReadDeadline(time.Now().Add(15 * time.Second))
	br := bufio.NewReader(c)
	ver, err := br.ReadByte()
	if err != nil || ver != 5 {
		return
	}
	n, err := br.ReadByte()
	if err != nil {
		return
	}
	methods := make([]byte, n)
	if _, err := io.ReadFull(br, methods); err != nil {
		return
	}
	offered := false
	for _, m := range methods {
		if m == 2 {
			offered = true
			break
		}
	}
	if !offered {
		c.Write([]byte{5, 0xff})
		return
	}
	c.Write([]byte{5, 2})
	aver, err := br.ReadByte()
	if err != nil || aver != 1 {
		return
	}
	ul, err := br.ReadByte()
	if err != nil {
		return
	}
	u := make([]byte, ul)
	if _, err := io.ReadFull(br, u); err != nil {
		return
	}
	pl, err := br.ReadByte()
	if err != nil {
		return
	}
	pw := make([]byte, pl)
	if _, err := io.ReadFull(br, pw); err != nil {
		return
	}
	if string(u) != p.user || string(pw) != p.pass {
		c.Write([]byte{1, 1})
		return
	}
	c.Write([]byte{1, 0})
	_ = c.SetReadDeadline(time.Time{})

	head := make([]byte, 4)
	if _, err := io.ReadFull(br, head); err != nil {
		return
	}
	if head[0] != 5 {
		return
	}
	cmd := head[1]
	host, port, err := readAddr(br, head[3])
	if err != nil {
		c.Write([]byte{5, 4, 0, 1, 0, 0, 0, 0, 0, 0})
		return
	}
	switch cmd {
	case 1:
		started := time.Now()
		// Resolve explicitly and with a deadline: the netstack's own resolver is the first thing
		// to break when the tunnel is not ready, and without a deadline it hangs forever.
		hosts := []string{host}
		if net.ParseIP(host) == nil {
			lctx, lcancel := context.WithTimeout(context.Background(), 10*time.Second)
			addrs, lerr := p.tnet.LookupContextHost(lctx, host)
			lcancel()
			log.Printf("socks: lookup %s -> %v err=%v (%s)", host, addrs, lerr,
				time.Since(started).Round(time.Millisecond))
			if lerr != nil || len(addrs) == 0 {
				c.Write([]byte{5, 4, 0, 1, 0, 0, 0, 0, 0, 0})
				return
			}
			hosts = preferV4Hosts(addrs)
		}
		var dst net.Conn
		var err error
		for _, h := range hosts {
			ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
			dst, err = p.tnet.DialContext(ctx, "tcp", net.JoinHostPort(h, strconv.Itoa(port)))
			cancel()
			if err == nil {
				host = h
				break
			}
		}
		if err != nil {
			log.Printf("socks: dial %s:%d failed: %v (%s)", host, port, err,
				time.Since(started).Round(time.Millisecond))
			c.Write([]byte{5, 4, 0, 1, 0, 0, 0, 0, 0, 0})
			return
		}
		c.Write([]byte{5, 0, 0, 1, 0, 0, 0, 0, 0, 0})
		var wg sync.WaitGroup
		wg.Add(1)
		var inBytes int64
		go func() {
			defer wg.Done()
			inBytes, _ = io.Copy(dst, br)
			// Pass the client's EOF on too: a client that half-closes after its request still
			// wants the response that is on its way.
			halfCloseWrite(dst)
		}()
		outBytes, _ := io.Copy(c, dst)
		halfCloseWrite(c)
		wg.Wait()
		log.Printf("socks: %s:%d done in=%d out=%d (%s)", host, port, inBytes, outBytes,
			time.Since(started).Round(time.Millisecond))
	case 3:
		p.handleUDP(c, br)
	default:
		c.Write([]byte{5, 7, 0, 1, 0, 0, 0, 0, 0, 0})
	}
}

func readAddr(br *bufio.Reader, atyp byte) (string, int, error) {
	var host string
	switch atyp {
	case 1:
		b := make([]byte, 4)
		if _, err := io.ReadFull(br, b); err != nil {
			return "", 0, err
		}
		host = net.IP(b).String()
	case 4:
		b := make([]byte, 16)
		if _, err := io.ReadFull(br, b); err != nil {
			return "", 0, err
		}
		host = net.IP(b).String()
	case 3:
		l, err := br.ReadByte()
		if err != nil {
			return "", 0, err
		}
		b := make([]byte, l)
		if _, err := io.ReadFull(br, b); err != nil {
			return "", 0, err
		}
		host = string(b)
	default:
		return "", 0, fmt.Errorf("atyp %d", atyp)
	}
	pb, err := br.ReadByte()
	if err != nil {
		return "", 0, err
	}
	pb2, err := br.ReadByte()
	if err != nil {
		return "", 0, err
	}
	return host, int(pb)<<8 | int(pb2), nil
}

func (p *proxy) handleUDP(c net.Conn, br *bufio.Reader) {
	relay, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: 0})
	if err != nil {
		c.Write([]byte{5, 1, 0, 1, 0, 0, 0, 0, 0, 0})
		return
	}
	defer relay.Close()
	addr := relay.LocalAddr().(*net.UDPAddr)
	c.Write([]byte{5, 0, 0, 1, 127, 0, 0, 1, byte(addr.Port >> 8), byte(addr.Port & 0xff)})

	var mu sync.Mutex
	var clientAddr *net.UDPAddr
	flows := map[string]udpFlow{}

	send := func(srcIP net.IP, srcPort int, payload []byte) {
		mu.Lock()
		to := clientAddr
		mu.Unlock()
		if to == nil {
			return
		}
		head := []byte{0, 0, 0}
		if ip4 := srcIP.To4(); ip4 != nil {
			head = append(head, 1)
			head = append(head, ip4...)
		} else {
			head = append(head, 4)
			head = append(head, srcIP.To16()...)
		}
		head = append(head, byte(srcPort>>8), byte(srcPort&0xff))
		relay.WriteToUDP(append(head, payload...), to)
	}

	// the TCP control connection keeps the association alive; when it goes, every associated
	// flow must go with it (sockets and reader goroutines) — otherwise they leak for good
	go func() {
		io.Copy(io.Discard, br)
		mu.Lock()
		for k, f := range flows {
			f.Close()
			delete(flows, k)
		}
		mu.Unlock()
		relay.Close()
	}()

	buf := make([]byte, 65535)
	for {
		n, from, err := relay.ReadFromUDP(buf)
		if err != nil {
			return
		}
		mu.Lock()
		if clientAddr == nil {
			clientAddr = from
		}
		mu.Unlock()
		pkt := buf[:n]
		if len(pkt) < 10 || pkt[0] != 0 || pkt[1] != 0 || pkt[2] != 0 {
			continue
		}
		atyp := pkt[3]
		var host string
		var off int
		switch atyp {
		case 1:
			host = net.IP(pkt[4:8]).String()
			off = 8
		case 4:
			if len(pkt) < 22 {
				continue
			}
			host = net.IP(pkt[4:20]).String()
			off = 20
		case 3:
			l := int(pkt[4])
			if len(pkt) < 5+l+2 {
				continue
			}
			host = string(pkt[5 : 5+l])
			off = 5 + l
		default:
			continue
		}
		port := int(pkt[off])<<8 | int(pkt[off+1])
		payload := pkt[off+2:]
		key := net.JoinHostPort(host, strconv.Itoa(port))
		mu.Lock()
		uc := flows[key]
		mu.Unlock()
		if uc == nil {
			ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
			var ip net.IP
			if parsed := net.ParseIP(host); parsed != nil {
				ip = parsed
			} else if list, err := p.tnet.LookupContextHost(ctx, host); err == nil && len(list) > 0 {
				ip = net.ParseIP(list[0])
			}
			cancel()
			if ip == nil {
				continue
			}
			nc, err := p.tnet.DialUDP(nil, &net.UDPAddr{IP: ip, Port: port})
			if err != nil {
				continue
			}
			mu.Lock()
			flows[key] = nc
			mu.Unlock()
			go func(nc udpFlow, ip net.IP, port int, key string) {
				rb := make([]byte, 65535)
				for {
					rn, err := nc.Read(rb)
					if err != nil {
						mu.Lock()
						if flows[key] == nc {
							delete(flows, key)
						}
						mu.Unlock()
						nc.Close()
						return
					}
					send(ip, port, rb[:rn])
				}
			}(nc, ip, port, key)
			uc = nc
		}
		uc.Write(payload)
	}
}
