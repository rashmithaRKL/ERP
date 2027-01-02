package main

import (
	"errors"
	"fmt"
	"strings"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
)

var (
	cfgmgr       = windows.NewLazySystemDLL("cfgmgr32.dll")
	listSize     = cfgmgr.NewProc("CM_Get_Device_Interface_List_SizeW")
	listPaths    = cfgmgr.NewProc("CM_Get_Device_Interface_ListW")
	bluetooth    = windows.NewLazySystemDLL("BluetoothApis.dll")
	findFirst    = bluetooth.NewProc("BluetoothFindFirstDevice")
	findNext     = bluetooth.NewProc("BluetoothFindNextDevice")
	findClose    = bluetooth.NewProc("BluetoothFindDeviceClose")
	usbPrintGUID = windows.GUID{Data1: 0x28d78fad, Data2: 0x5a12, Data3: 0x11d1, Data4: [8]byte{0xae, 0x5b, 0, 0, 0xf8, 0x03, 0xa8, 0xc2}}
	serialGUID   = windows.GUID{Data1: 0x1101, Data3: 0x1000, Data4: [8]byte{0x80, 0, 0, 0x80, 0x5f, 0x9b, 0x34, 0xfb}}
)

const (
	usbPrint1284 = 0x220034 // IOCTL_USBPRINT_GET_1284_ID
	soRcvTimeo   = 0x1006
)

func localPrinters() []printer { return append(usbPrinters(), pairedPrinters()...) }

func sendLocal(p printer, job []byte) error {
	if p.Kind == "usb" {
		return writeUSB(p.ID, job)
	}
	return writeBluetooth(p.ID, job)
}

// Windows' own usbprint.sys exposes every USB printer here, with or without a manufacturer's driver.
func usbPrinters() []printer {
	var size uint32
	if r, _, _ := listSize.Call(uintptr(unsafe.Pointer(&size)), uintptr(unsafe.Pointer(&usbPrintGUID)), 0, 0); r != 0 || size < 2 {
		return nil
	}
	buf := make([]uint16, size)
	if r, _, _ := listPaths.Call(uintptr(unsafe.Pointer(&usbPrintGUID)), 0, uintptr(unsafe.Pointer(&buf[0])), uintptr(size), 0); r != 0 {
		return nil
	}
	found := []printer{}
	for len(buf) > 0 && buf[0] != 0 {
		path := windows.UTF16ToString(buf)
		buf = buf[len(windows.StringToUTF16(path)):]
		p := printer{Kind: "usb", ID: path, Name: "USB printer"}
		if id := deviceID(path); id != "" {
			p.Name, p.Label = parse1284(id)
		}
		found = append(found, p)
	}
	return found
}

func openUSB(path string) (windows.Handle, error) {
	name, err := windows.UTF16PtrFromString(path)
	if err != nil {
		return 0, err
	}
	return windows.CreateFile(name, windows.GENERIC_READ|windows.GENERIC_WRITE, windows.FILE_SHARE_READ|windows.FILE_SHARE_WRITE, nil, windows.OPEN_EXISTING, windows.FILE_FLAG_OVERLAPPED, 0)
}

// finish waits for one overlapped call, and cancels it when the printer stops answering (no paper, cover open).
func finish(h windows.Handle, err error, o *windows.Overlapped, wait time.Duration) (uint32, error) {
	if err != nil && !errors.Is(err, windows.ERROR_IO_PENDING) {
		return 0, err
	}
	var n uint32
	if s, _ := windows.WaitForSingleObject(o.HEvent, uint32(max(wait, 0).Milliseconds())); s != windows.WAIT_OBJECT_0 {
		windows.CancelIoEx(h, o)
		windows.GetOverlappedResult(h, o, &n, true)
		return n, errors.New("printer did not respond")
	}
	err = windows.GetOverlappedResult(h, o, &n, false)
	return n, err
}

func deviceID(path string) string {
	h, err := openUSB(path)
	if err != nil {
		return ""
	}
	defer windows.CloseHandle(h)
	event, err := windows.CreateEvent(nil, 1, 0, nil)
	if err != nil {
		return ""
	}
	defer windows.CloseHandle(event)
	o := &windows.Overlapped{HEvent: event}
	buf := make([]byte, 1024)
	n, err := finish(h, windows.DeviceIoControl(h, usbPrint1284, nil, 0, &buf[0], uint32(len(buf)), nil, o), o, time.Second)
	if err != nil || n < 3 {
		return ""
	}
	return strings.TrimRight(string(buf[2:n]), "\x00")
}

func writeUSB(path string, job []byte) error {
	h, err := openUSB(path)
	if err != nil {
		return err
	}
	defer windows.CloseHandle(h)
	event, err := windows.CreateEvent(nil, 1, 0, nil)
	if err != nil {
		return err
	}
	defer windows.CloseHandle(event)
	end := time.Now().Add(sendLimit)
	for len(job) > 0 {
		chunk := job[:min(len(job), 4096)]
		windows.ResetEvent(event)
		o := &windows.Overlapped{HEvent: event}
		n, err := finish(h, windows.WriteFile(h, chunk, nil, o), o, time.Until(end))
		if err != nil {
			return err
		}
		if n == 0 {
			return errors.New("incomplete USB print")
		}
		job = job[n:]
	}
	return nil
}

type btSearch struct {
	size                                                       uint32
	authenticated, remembered, unknown, connected, issueSearch int32
	timeout                                                    uint8
	radio                                                      windows.Handle
}

type btDevice struct {
	size                                 uint32
	address                              uint64
	class                                uint32
	connected, remembered, authenticated int32
	seen, used                           windows.Systemtime
	name                                 [248]uint16
}

// Only devices already paired in Windows settings. Nothing is scanned or paired here.
func pairedPrinters() []printer {
	if findFirst.Find() != nil {
		return nil
	}
	search := btSearch{authenticated: 1, remembered: 1}
	search.size = uint32(unsafe.Sizeof(search))
	var d btDevice
	d.size = uint32(unsafe.Sizeof(d))
	h, _, _ := findFirst.Call(uintptr(unsafe.Pointer(&search)), uintptr(unsafe.Pointer(&d)))
	if h == 0 {
		return nil
	}
	defer findClose.Call(h)
	found := []printer{}
	for {
		if d.authenticated != 0 && mayPrint(d.class) {
			found = append(found, printer{Kind: "bluetooth", ID: fmt.Sprintf("%012x", d.address), Name: windows.UTF16ToString(d.name[:])})
		}
		if r, _, _ := findNext.Call(h, uintptr(unsafe.Pointer(&d))); r == 0 {
			return found
		}
	}
}

func writeBluetooth(id string, job []byte) error {
	var address uint64
	if _, err := fmt.Sscanf(id, "%012x", &address); err != nil {
		return err
	}
	var data windows.WSAData
	if err := windows.WSAStartup(0x202, &data); err != nil {
		return err
	}
	defer windows.WSACleanup()
	s, err := windows.Socket(windows.AF_BTH, windows.SOCK_STREAM, windows.BTHPROTO_RFCOMM)
	if err != nil {
		return err
	}
	defer windows.Closesocket(s)
	windows.SetsockoptInt(s, windows.SOL_SOCKET, windows.SO_SNDTIMEO, int(sendLimit.Milliseconds()))
	windows.SetsockoptInt(s, windows.SOL_SOCKET, soRcvTimeo, 2000)
	if err := windows.Connect(s, &windows.SockaddrBth{BtAddr: address, ServiceClassId: serialGUID}); err != nil {
		return err
	}
	end := time.Now().Add(sendLimit)
	for len(job) > 0 {
		if time.Now().After(end) {
			return errors.New("printer did not respond")
		}
		chunk := job[:min(len(job), 1024)]
		var n uint32
		if err := windows.WSASend(s, &windows.WSABuf{Len: uint32(len(chunk)), Buf: &chunk[0]}, 1, &n, 0, nil, nil); err != nil {
			return err
		}
		if n == 0 {
			return errors.New("incomplete Bluetooth print")
		}
		job = job[n:]
	}
	// Let the last bytes leave before the link closes.
	windows.Shutdown(s, windows.SHUT_WR)
	var b [64]byte
	var n, flags uint32
	windows.WSARecv(s, &windows.WSABuf{Len: uint32(len(b)), Buf: &b[0]}, 1, &n, &flags, nil, nil)
	return nil
}
