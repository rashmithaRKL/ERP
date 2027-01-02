//go:build !windows

package main

import "errors"

// On other systems the ERP page connects to USB and Bluetooth printers through the browser.
func localPrinters() []printer { return nil }

func sendLocal(printer, []byte) error { return errors.New("unsupported") }
