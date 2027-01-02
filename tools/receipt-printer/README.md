# DexLanka receipt printer helper

Build on a trusted machine with the Go version specified in go.mod or later. From this directory run

```sh
go mod verify
go test ./...
go vet ./...
GOOS=windows go vet ./...
CGO_ENABLED=0 GOOS=windows GOARCH=amd64 go build -trimpath -o DexLanka-Printer.exe .
CGO_ENABLED=0 GOOS=darwin GOARCH=arm64 go build -trimpath -o DexLanka-Printer .
```

Use GOARCH=amd64 for Intel Macs. Include the Go and module licence notices when distributing builds. The ERP offers `apps/erp-web/public/downloads/DexLanka-Printer-Bridge-windows.zip` in the Printer window. Rebuild that file, with its licences and START-HERE.txt, whenever the helper changes. Run on the checkout computer only. See the [shop instructions](../../docs/clients/RECEIPT_PRINTING.md).

The local browser window accepts receipt messages only from its opener at https://erp.dexlanka.com. A different deployment needs its own pinned origin in picker.html. The HTTP server binds to 127.0.0.1:17936. Only the local picker posts jobs to that origin. The ERP supplies a 384 or 576 dot packed raster, up to 16,000 rows. The picker supplies the selected destination. The helper builds ESC/POS or TSPL raster commands and sends one job at a time. Network printers must be on the local subnet and use TCP port 9100. On Windows, USB printers are opened through the system's own usbprint.sys interface, and Bluetooth printers through RFCOMM to a device already paired in Windows. A USB or Bluetooth target must match a printer connected at that moment. It does not implement a generic command or network proxy. Treat shop devices and the till computer as trusted. DNS-SD identifiers are routing hints, not authenticated hardware identities.
