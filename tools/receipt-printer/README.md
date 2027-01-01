# DexLanka LAN receipt helper

Build on a trusted machine with the Go version specified in go.mod or later. From this directory run

```sh
go mod verify
go test ./...
go vet ./...
CGO_ENABLED=0 GOOS=windows GOARCH=amd64 go build -trimpath -o DexLanka-Printer.exe .
CGO_ENABLED=0 GOOS=darwin GOARCH=arm64 go build -trimpath -o DexLanka-Printer .
```

Use GOARCH=amd64 for Intel Macs. Include the Go and module licence notices when distributing builds. Run on the checkout computer only. See the [shop instructions](../../docs/clients/RECEIPT_PRINTING.md).

The local browser window accepts receipt messages only from its opener at https://erp.dexlanka.com. A different deployment needs its own pinned origin in picker.html. The HTTP server binds to 127.0.0.1:17936. Only the local picker posts jobs to that origin. The ERP supplies a 384 or 576 dot packed raster, up to 16,000 rows. The picker supplies the selected destination. The helper verifies the local subnet, constructs ESC/POS raster bands and sends one job at a time on TCP port 9100. It does not implement a generic command or network proxy. Treat shop devices and the till computer as trusted. DNS-SD identifiers are routing hints, not authenticated hardware identities.
