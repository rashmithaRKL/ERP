# Direct receipt printing on a DexLanka till

Pilot for 203 dpi ESC/POS thermal printers. Keep the system print dialog available until the shop has checked a real slip. A printer labelled USB or Bluetooth may use a different command language. Do not select a payment terminal or other device for this test.

## First setup

1. Use Chrome or Edge on the till computer and sign in at [Point of sale](https://erp.dexlanka.com/pos).
2. Select **Printer** beside **Lock terminal**, or open **Registers & payments → Printer**.
3. Choose the connection below and allow the computer to show its device picker. If a button is grey, this browser does not expose that connection.
4. Choose the same roll width as the register, **80 mm** (576 dots) or **58 mm** (384 dots). Use **Print test slip**. Verify the ruler reaches both edges and all three scripts are readable. If characters appear as boxes, check the computer’s Sinhala and Tamil fonts.
5. Select **Printed correctly · Save** only after the test slip comes out. The browser remembers one printer on this till for all cashiers. Set up each till separately. To switch printers, choose **Use system dialog** first, then repeat setup.

### Printer bridge (recommended)

The bridge is the small DexLanka printer helper running on the till computer. It needs no manufacturer's driver. On Windows it reaches USB, paired Bluetooth and network printers. On a Mac it reaches network printers only.

1. On a Windows till choose **Printer → Download printer bridge for Windows**. Unzip it and start **DexLanka-Printer**. The pilot packages are unsigned, so Windows may show a warning. Follow your shop’s software policy. Keep its window open.
2. Connect the printer. For USB, plug it in. For Bluetooth, pair it in **Windows Settings → Bluetooth & devices** first.
3. In the ERP choose **Printer → Printer bridge**. Allow the popup, and choose the printer in it. Keep the popup open.
4. Return to the ERP tab and use **Print test slip**.

If the slip is wrong, change these in the popup and print another test slip. They are remembered for that printer.

| Slip | Setting |
|---|---|
| Strange characters, commands as text, or nothing | Change **Printer type**. Printers such as the XP-T361U can work as a receipt or a label printer. |
| Upside down | **Turn the receipt the other way up** |
| Left side cut | **Move right**, starting with 4 mm |

A USB printer without its own serial number can need choosing again after moving it to another socket.

#### Network printers

For the Choice Of Collection XP-80A, try LAN first. Connect the printer by Ethernet to the shop router and use a computer on the same private subnet. Use a trusted shop network. Raw port 9100 is unencrypted and must stay inside the shop.

Unzip the DexLanka printer helper for the computer and run it there. Keep the terminal open and choose **Printer bridge** in the ERP. Allow the local popup. The helper listens only on the computer's loopback address.

- Choose the printer advertised in the popup. Discovery uses DNS-SD for raw printers on port 9100. The helper looks up the selected service name and host again before each job. It stops if the result is missing or ambiguous.
- If no printer appears, find the IPv4 address on the printer’s self-test slip. For an XP-80A, switch on while holding **FEED**. Reserve the address on the shop router before using **Fixed address**. Do not rely on a changing DHCP address for this option.
- Leave the popup open and return to the ERP tab. The connection can resume after a reload. If you close either window, choose **Printer bridge** again. A saved advertised printer is reselected when it matches. For a fixed address, verify and confirm it again. To stop, close the popup and press Ctrl+C in the helper terminal.

### USB in the browser

Connect the printer and choose **USB in browser**. Pick a printer-class device with a writable bulk interface. The browser can find an authorised printer again by vendor, product and serial number. If the printer has no serial number, select it again after reopening the page. Some operating systems reserve USB printers for their print service. Windows usually does. If access fails, use the printer bridge. Do not replace a working driver just to test this feature.

### Bluetooth in the browser

- **Bluetooth LE** uses a writable ESC/POS UART service. Turn the printer on, keep it nearby and select it in the browser. Reselect if the browser cannot recall it. Large jobs can take longer than LAN or USB.
- **Bluetooth Classic** uses a paired serial printer (SPP). Pair it in system settings before opening the browser picker. Select the serial port again after a page reload because it has no reliable browser identifier.

See Chrome’s [WebUSB](https://developer.chrome.com/docs/capabilities/usb), [Bluetooth LE](https://developer.chrome.com/docs/capabilities/bluetooth) and [Bluetooth serial](https://developer.chrome.com/blog/serial-over-bluetooth) guides for platform support and permission requirements.

## At checkout

The regular **Print receipt** action sends the existing receipt as a bitmap. Offline receipts, copies and returns follow the same preference. Verify the paper before choosing **It printed**. A successful data transfer cannot confirm paper output. If there is a problem, check the paper before accepting the optional system print dialog. Never repeat the payment. Switch back with **Printer → Use system dialog**.

Product labels, statements and cash-drawer slips keep their existing system printing routes. Direct receipts do not trigger a drawer pulse. A document that exceeds the renderer limits or differs from the saved roll width needs the system dialog.

## Verification matrix

| Path | Checked in software | Still needs shop verification |
|---|---|---|
| LAN | Browser popup, simulated discovery, reload, width guard, bitmap transfer, Go request checks and ESC/POS encoding | Real XP-80A, router discovery, fixed address and cutter |
| Bridge USB and Bluetooth | Windows compile and vet, device matching, both command languages, picker with a simulated USB printer | A real Windows till, every connection, paper |
| USB in browser | Mock interface, short write, duplicate identifiers and cleanup | OS ownership, permission and paper |
| BLE | Mock UART writes and disconnect | Device service UUID, speed and complete print |
| Classic | Mock SPP selection, write, release and close | Pairing, platform support and paper |

The local helper source and build notes are in [tools/receipt-printer](../../tools/receipt-printer/README.md).
