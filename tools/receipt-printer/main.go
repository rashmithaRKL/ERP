// DexLanka receipt printer helper: network, and on Windows USB and paired Bluetooth, without a printer driver. Only the local picker chooses a printer.
// The ERP tab can submit a bounded bitmap, never socket addresses or printer commands.
package main

import (
	"bufio"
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
	"os"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/grandcat/zeroconf"
)

const host = "127.0.0.1:17936"

//go:embed picker.html
var picker []byte

// A whole job, including the time the printer needs to work through a long receipt.
const sendLimit = 45 * time.Second

type printer struct {
	Kind  string // network, usb or bluetooth
	ID    string // the device, for usb and bluetooth
	Name  string
	IP    string
	Label bool // the printer reports only a label language
}

// parse1284 reads the name and languages a USB printer reports about itself.
func parse1284(id string) (name string, label bool) {
	fields := map[string]string{}
	for _, f := range strings.Split(id, ";") {
		if k, v, ok := strings.Cut(f, ":"); ok {
			fields[strings.ToUpper(strings.TrimSpace(k))] = strings.TrimSpace(v)
		}
	}
	first := func(keys ...string) string {
		for _, k := range keys {
			if fields[k] != "" {
				return fields[k]
			}
		}
		return ""
	}
	name = strings.TrimSpace(first("MFG", "MANUFACTURER") + " " + first("MDL", "MODEL"))
	if name == "" {
		name = "USB printer"
	}
	commands := strings.ToUpper(first("CMD", "COMMAND SET"))
	return name, strings.Contains(commands, "TSPL") && !strings.Contains(commands, "ESC")
}

// mayPrint leaves out paired computers, phones, headsets and keyboards. Cheap printers often report no class.
func mayPrint(class uint32) bool {
	switch class >> 8 & 31 {
	case 1, 2, 4, 5, 7:
		return false
	}
	return true
}

// pick finds a USB or Bluetooth printer among those connected now, so a request can never open another device.
func pick(printers []printer, kind, id string) (printer, error) {
	for _, p := range printers {
		if id != "" && p.Kind == kind && p.ID == id {
			return p, nil
		}
	}
	return printer{}, errors.New("printer unavailable")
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
					found = append(found, printer{Kind: "network", Name: e.Instance + " · " + e.HostName, IP: ip.String()})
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

func send(ip string, job []byte) error {
	c, err := net.DialTimeout("tcp4", net.JoinHostPort(ip, "9100"), 3*time.Second)
	if err != nil {
		return err
	}
	defer c.Close()
	if err = c.SetWriteDeadline(time.Now().Add(sendLimit)); err != nil {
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
		json.NewEncoder(w).Encode(append(localPrinters(), discover(r.Context())...))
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
	shift, err := strconv.Atoi(q.Get("shift"))
	if err != nil {
		http.Error(w, "Invalid shift", 400)
		return
	}
	job, err := encode(width, pixels, layout{label: q.Get("language") == "label", turn: q.Get("turn") == "1", shift: shift})
	if err != nil {
		http.Error(w, "Invalid raster", 400)
		return
	}
	if kind := q.Get("kind"); kind == "usb" || kind == "bluetooth" {
		var p printer
		if p, err = pick(localPrinters(), kind, q.Get("id")); err == nil {
			err = sendLocal(p, job)
		}
	} else {
		var ip string
		if ip, err = resolve(r.Context(), strings.TrimSpace(q.Get("name")), q.Get("ip"), discover); err == nil {
			err = send(ip, job)
		}
	}
	if err != nil {
		log.Print("Print failed: ", err)
		http.Error(w, "Check printer", 502)
		return
	}
	w.WriteHeader(204)
}

func main() {
	fmt.Println("DexLanka receipt helper is ready. Keep this window open. In Point of sale choose Printer > Printer bridge. Press Ctrl+C to stop.")
	server := http.Server{Addr: host, Handler: http.HandlerFunc(serve), ReadTimeout: 5 * time.Second, WriteTimeout: sendLimit + 15*time.Second, IdleTimeout: 30 * time.Second, MaxHeaderBytes: 8192}
	fmt.Println("The helper could not start. It may already be open in another window.", server.ListenAndServe())
	fmt.Println("Press Enter to close.")
	bufio.NewReader(os.Stdin).ReadString('\n')
	os.Exit(1)
}
