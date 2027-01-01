// DexLanka LAN receipt helper. Only the local picker chooses a printer.
// The ERP tab can submit a bounded bitmap, never socket addresses or printer commands.
package main

import (
	"bytes"
	"context"
	_ "embed"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/grandcat/zeroconf"
)

const host = "127.0.0.1:17936"

//go:embed picker.html
var picker []byte

type printer struct {
	Name string
	IP   string
}

var gate sync.Mutex

func local(ip net.IP) bool {
	if ip.To4() == nil || !ip.IsPrivate() {
		return false
	}
	addrs, _ := net.InterfaceAddrs()
	for _, a := range addrs {
		if n, ok := a.(*net.IPNet); ok && n.IP.To4() != nil && n.Contains(ip) && !ip.Equal(n.IP) {
			return true
		}
	}
	return false
}

// Only advertised raw printing services. Never probe arbitrary addresses on the subnet.
func discover(ctx context.Context) []printer {
	found := []printer{}
	resolver, err := zeroconf.NewResolver(zeroconf.SelectIPTraffic(zeroconf.IPv4))
	if err != nil {
		return found
	}
	ctx, cancel := context.WithTimeout(ctx, 2400*time.Millisecond)
	defer cancel()
	entries := make(chan *zeroconf.ServiceEntry, 16)
	if resolver.Browse(ctx, "_pdl-datastream._tcp", "local.", entries) != nil {
		return found
	}
	for {
		select {
		case <-ctx.Done():
			return found
		case e, ok := <-entries:
			if !ok {
				return found
			}
			if e.Port != 9100 {
				continue
			}
			for _, ip := range e.AddrIPv4 {
				if local(ip) {
					found = append(found, printer{e.Instance + " · " + e.HostName, ip.String()})
				}
			}
		}
	}
}

func resolve(ctx context.Context, name, ip string, lookup func(context.Context) []printer) (string, error) {
	if name != "" {
		ip = ""
		for _, p := range lookup(ctx) {
			if name == p.Name {
				if ip != "" && ip != p.IP {
					return "", errors.New("ambiguous printer")
				}
				ip = p.IP
			}
		}
	}
	if !local(net.ParseIP(ip)) {
		return "", errors.New("printer unavailable")
	}
	return ip, nil
}

func encode(width int, pixels []byte) ([]byte, error) {
	if width != 384 && width != 576 {
		return nil, errors.New("paper width")
	}
	stride := width / 8
	rows := len(pixels) / stride
	if rows < 1 || rows > 16000 || len(pixels)%stride != 0 {
		return nil, errors.New("invalid raster")
	}
	var b bytes.Buffer
	b.Write([]byte{27, 64})
	for y := 0; y < rows; y += 128 {
		h := min(128, rows-y)
		b.Write([]byte{29, 118, 48, 0, byte(stride), 0, byte(h), 0})
		b.Write(pixels[y*stride : (y+h)*stride])
	}
	b.Write([]byte{29, 86, 1})
	return b.Bytes(), nil
}

func send(ip string, job []byte) error {
	c, err := net.DialTimeout("tcp4", net.JoinHostPort(ip, "9100"), 3*time.Second)
	if err != nil {
		return err
	}
	defer c.Close()
	if err = c.SetWriteDeadline(time.Now().Add(9 * time.Second)); err != nil {
		return err
	}
	_, err = io.Copy(c, bytes.NewReader(job))
	return err
}

func serve(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("Content-Security-Policy", "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'")
	if r.Host != host {
		http.Error(w, "Invalid host", 403)
		return
	}
	if r.Method == "GET" && r.URL.Path == "/" {
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		w.Write(picker)
		return
	}
	if r.Method != "POST" || r.Header.Get("Origin") != "http://"+host || r.Header.Get("Content-Type") != "application/octet-stream" {
		http.Error(w, "Local picker only", 403)
		return
	}
	if !gate.TryLock() {
		http.Error(w, "Busy", 409)
		return
	}
	defer gate.Unlock()
	if r.URL.Path == "/discover" {
		w.Header().Set("Content-Type", "application/json")
		json.NewEncoder(w).Encode(discover(r.Context()))
		return
	}
	if r.URL.Path != "/print" {
		http.NotFound(w, r)
		return
	}
	q := r.URL.Query()
	width, _ := strconv.Atoi(q.Get("width"))
	pixels, err := io.ReadAll(http.MaxBytesReader(w, r.Body, 576/8*16000))
	if err != nil {
		http.Error(w, "Invalid body", 400)
		return
	}
	job, err := encode(width, pixels)
	if err != nil {
		http.Error(w, "Invalid raster", 400)
		return
	}
	ip, err := resolve(r.Context(), strings.TrimSpace(q.Get("name")), q.Get("ip"), discover)
	if err != nil || send(ip, job) != nil {
		http.Error(w, "Check printer", 502)
		return
	}
	w.WriteHeader(204)
}

func main() {
	fmt.Println("DexLanka receipt helper is ready. Keep this window open. In Point of sale choose Printer > Network. Press Ctrl+C to stop.")
	server := http.Server{Addr: host, Handler: http.HandlerFunc(serve), ReadTimeout: 5 * time.Second, WriteTimeout: 18 * time.Second, IdleTimeout: 30 * time.Second, MaxHeaderBytes: 8192}
	log.Fatal(server.ListenAndServe())
}
