package main

import (
	"bytes"
	"net"
	"net/http/httptest"
	"testing"
)

func TestRaster(t *testing.T) {
	for _, w := range []int{384, 576} {
		stride := w / 8
		job, err := encode(w, make([]byte, stride*129), layout{})
		if err != nil {
			t.Fatal(err)
		}
		if !bytes.Equal(job[:10], []byte{27, 64, 29, 118, 48, 0, byte(stride), 0, 128, 0}) || !bytes.Equal(job[10+stride*128:18+stride*128], []byte{29, 118, 48, 0, byte(stride), 0, 1, 0}) || !bytes.Equal(job[len(job)-3:], []byte{29, 86, 1}) {
			t.Fatal("bad command stream")
		}
	}
	for _, tc := range [][2]int{{0, 0}, {385, 48}, {384, 0}, {576, 73}, {384, 48 * 16001}} {
		if _, err := encode(tc[0], make([]byte, tc[1]), layout{}); err == nil {
			t.Fatal(tc)
		}
	}
}

func TestLayouts(t *testing.T) {
	pixels := make([]byte, 72*16)
	pixels[0] = 128 // the top left dot
	job, _ := encode(576, pixels, layout{turn: true, shift: 4})
	if !bytes.Equal(job[2:6], []byte{29, 76, 32, 0}) || job[len(job)-4] != 1 {
		t.Fatal("turned or shifted ESC/POS")
	}
	job, _ = encode(576, pixels, layout{label: true, shift: 4})
	head, rest, ok := bytes.Cut(job, []byte("BITMAP 0,0,72,16,0,"))
	if !ok || !bytes.Contains(head, []byte("SIZE 76 mm,2.0 mm\r\n")) || !bytes.Contains(head, []byte("REFERENCE 32,0\r\n")) {
		t.Fatalf("label header %q", head)
	}
	if rest[0] != 127 || rest[1] != 255 || string(rest[len(pixels):]) != "\r\nPRINT 1,1\r\n" {
		t.Fatal("label bitmap")
	}
	for _, shift := range []int{-1, 9} {
		if _, err := encode(576, pixels, layout{shift: shift}); err == nil {
			t.Fatal(shift)
		}
	}
}

func TestPrinterIdentity(t *testing.T) {
	for id, want := range map[string]printer{
		"MFG:Xprinter;CMD:TSPL;MDL:XP-T361U;":              {Name: "Xprinter XP-T361U", Label: true},
		"MANUFACTURER:A;COMMAND SET:ESC/POS,TSPL;MODEL:B;": {Name: "A B"},
		"nonsense": {Name: "USB printer"},
	} {
		if name, label := parse1284(id); name != want.Name || label != want.Label {
			t.Fatal(id, name, label)
		}
	}
	for class, want := range map[uint32]bool{0: true, 0x680: true, 0x1f00: true, 0x5a020c: false, 0x240404: false, 0x10c: false} {
		if mayPrint(class) != want {
			t.Fatalf("%x", class)
		}
	}
	list := []printer{{Kind: "usb", ID: "a"}}
	if _, err := pick(list, "usb", "a"); err != nil {
		t.Fatal(err)
	}
	for _, tc := range [][2]string{{"usb", `\\.\PhysicalDrive0`}, {"bluetooth", "a"}, {"usb", ""}} {
		if _, err := pick(list, tc[0], tc[1]); err == nil {
			t.Fatal(tc)
		}
	}
}

func TestRejectForeignRequests(t *testing.T) {
	for _, tc := range [][3]string{{"example.org", "http://" + host, "application/octet-stream"}, {host, "https://example.org", "application/octet-stream"}, {host, "", "application/octet-stream"}, {host, "http://" + host, "text/plain"}} {
		r := httptest.NewRequest("POST", "http://"+tc[0]+"/print", nil)
		r.Header.Set("Origin", tc[1])
		r.Header.Set("Content-Type", tc[2])
		w := httptest.NewRecorder()
		serve(w, r)
		if w.Code != 403 {
			t.Fatalf("%v got %d", tc, w.Code)
		}
	}
	for _, ip := range []string{"127.0.0.1", "::1", "169.254.169.254", "::", "8.8.8.8", "224.0.0.251", "0.0.0.0"} {
		if local(net.ParseIP(ip)) {
			t.Fatal(ip)
		}
	}
}
