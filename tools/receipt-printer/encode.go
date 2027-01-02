package main

import (
	"bytes"
	"errors"
	"fmt"
	"math/bits"
)

type layout struct {
	label bool // TSPL instead of ESC/POS
	turn  bool // print the receipt the other way up
	shift int  // millimetres to the right
}

const dotsPerMM = 8 // 203 dpi

func encode(width int, pixels []byte, o layout) ([]byte, error) {
	if width != 384 && width != 576 {
		return nil, errors.New("paper width")
	}
	if o.shift < 0 || o.shift > 8 {
		return nil, errors.New("shift")
	}
	stride := width / 8
	rows := len(pixels) / stride
	if rows < 1 || rows > 16000 || len(pixels)%stride != 0 {
		return nil, errors.New("invalid raster")
	}
	if o.turn {
		turned := make([]byte, len(pixels))
		for i, b := range pixels {
			turned[len(pixels)-1-i] = bits.Reverse8(b)
		}
		pixels = turned
	}
	if o.label {
		return tspl(width, rows, pixels, o.shift), nil
	}
	var b bytes.Buffer
	b.Write([]byte{27, 64})
	if o.shift > 0 {
		b.Write([]byte{29, 76, byte(o.shift * dotsPerMM), 0})
	}
	for y := 0; y < rows; y += 128 {
		h := min(128, rows-y)
		b.Write([]byte{29, 118, 48, 0, byte(stride), 0, byte(h), 0})
		b.Write(pixels[y*stride : (y+h)*stride])
	}
	b.Write([]byte{29, 86, 1})
	return b.Bytes(), nil
}

// The label is exactly as long as the receipt, on continuous paper. TSPL bitmaps use 0 for black.
func tspl(width, rows int, pixels []byte, shift int) []byte {
	var b bytes.Buffer
	fmt.Fprintf(&b, "\r\nSIZE %d mm,%.1f mm\r\nGAP 0 mm,0 mm\r\nDIRECTION 0\r\nREFERENCE %d,0\r\nCLS\r\nBITMAP 0,0,%d,%d,0,",
		width/dotsPerMM+shift, float64(rows)/dotsPerMM, shift*dotsPerMM, width/8, rows)
	for _, p := range pixels {
		b.WriteByte(^p)
	}
	b.WriteString("\r\nPRINT 1,1\r\n")
	return b.Bytes()
}
