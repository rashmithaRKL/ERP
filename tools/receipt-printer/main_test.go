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
		job, err := encode(w, make([]byte, stride*129))
		if err != nil {
			t.Fatal(err)
		}
		if !bytes.Equal(job[:10], []byte{27, 64, 29, 118, 48, 0, byte(stride), 0, 128, 0}) || !bytes.Equal(job[10+stride*128:18+stride*128], []byte{29, 118, 48, 0, byte(stride), 0, 1, 0}) || !bytes.Equal(job[len(job)-3:], []byte{29, 86, 1}) {
			t.Fatal("bad command stream")
		}
	}
	for _, tc := range [][2]int{{0, 0}, {385, 48}, {384, 0}, {576, 73}, {384, 48 * 16001}} {
		if _, err := encode(tc[0], make([]byte, tc[1])); err == nil {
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
