# Choice Of Collection: barcode scanner, receipt printer and labels

A plain-language setup guide for the two devices Choice Of Collection bought, and for printing barcode labels for
products that have no barcode. It works the same for any shop on DexLanka with these devices.

Devices:

1. **Xprinter desktop 2D barcode scanner** (USB, plug and play). Reads normal barcodes and QR codes.
2. **Xprinter XP-80A** receipt printer (80 mm paper, USB and LAN, auto cutter, cash-drawer port).

The shop computer runs Windows with Google Chrome or Microsoft Edge.

---

## 1. The barcode scanner

The scanner works like a keyboard: when it reads a barcode it "types" the numbers very fast and then
presses a key at the end (the *suffix*).

**Set it up**

1. Plug the scanner into a USB port. Windows finds it by itself; no driver is needed.
2. Open Notepad and scan any barcode. The numbers should appear and the cursor should jump to a new line.
   - If letters or symbols come out wrong, scan the **"USB keyboard: US English"** setup code in the
     scanner's manual.
   - If the cursor does not move to a new line, scan the **"Add suffix: CR (Enter)"** setup code in the
     manual. DexLanka also works with a **Tab** suffix or **no suffix**, but Enter is the most reliable.
   - If the manual offers **"AIM ID"** or **"Code ID"** prefixes, leave them off. DexLanka removes them if
     they are on, but codes read more cleanly without them.
3. In DexLanka open **Products → Add product**, click the barcode box and scan a product. The number
   appears, the system checks it and the cursor moves to **Product name** by itself.

**Where scanning works**

- **Point of sale (till):** scan with the cursor anywhere on the sale screen. The item is added to the sale.
  A scan never types into an open window; close the window and scan again.
- **Add product:** the barcode box at the top.
- **Products list:** the search box. Scanning opens the product that has that barcode.

QR codes that contain only the barcode number work like a normal barcode. GS1 QR codes on packaged goods
(which start with "01" and the product's barcode) are also recognised.

---

## 2. The XP-80A receipt printer

For direct network, USB or Bluetooth printing on a compatible receipt printer, see [Direct receipt printing](RECEIPT_PRINTING.md). Test the actual printer before using it for sales. The driver and drawer instructions below apply to the system print dialog.

**Install it for system printing**

1. Install the **Xprinter Windows driver** from the CD or the Xprinter website ("XP-80" / "POS-80" driver).
2. USB: plug it in and choose the USB port the installer offers.
   LAN: connect the network cable, hold the **FEED** button while switching the printer on to print its
   self-test page, and note the **IP address** on it. In the driver, add a "Standard TCP/IP port" with that
   IP address. Give the printer a fixed IP address on your router so it does not change.
3. In Windows **Printers & scanners**, open the XP-80A → **Printing preferences** and set:
   - **Paper size:** `80(72.1) x 210 mm` (or the 80 mm roll size the driver lists).
   - **Cutter:** cut after every page (the driver calls it "Paper cut" or "Cut at end of page").
4. In DexLanka: **Point of sale → Registers & payments**, edit the register and set **Paper width** to
   **80 mm**, then click **Test receipt printer**. Both ends of the ruler line on the test slip must print.
   If one end is cut off, check the paper size above and choose **Margins: None** in the browser's print
   window.

**Every time you print from the browser**

In the print window choose: **Printer** XP-80A, **Margins** None, **Scale** 100 (Default), **Headers and
footers** off. Chrome and Edge remember these settings.

**Printing receipts without the print window (optional)**

Chrome can print straight to the default printer without asking. Make the XP-80A the **default printer**
in Windows, then start Chrome with the `--kiosk-printing` option: right-click the Chrome shortcut on the
till → **Properties** → at the end of **Target** add a space and `--kiosk-printing`, for example

```
"C:\Program Files\Google\Chrome\Application\chrome.exe" --kiosk-printing
```

Close every Chrome window and start it again from that shortcut. Use this only on the till computer: every
print from that Chrome goes straight to the receipt printer.

**Cash drawer**

A web browser cannot send the "open drawer" signal by itself. Plug the drawer cable into the printer's
**DK** (cash drawer) port, then in the XP-80A **Printing preferences** turn on **"Open cash drawer"**
(sometimes under "Cash drawer" → "Open before/after printing"). The drawer then opens whenever a receipt
prints. To open it without a sale, record **Open drawer without a sale** in the till's drawer activity and
print its slip.

---

## 3. Barcode labels for products without a barcode

**Make the barcode**

- New product: in **Add product**, click **No barcode? Generate one**. The system makes a new barcode that
  no other product uses. After saving, click **Print label**.
- Existing product: open it in **Products** → **Barcodes** → **Generate barcode**.
- Many products at once: in **Products**, choose **Products without barcode** in the barcode filter. Click
  **Generate barcodes for all … without one**, or tick some products and click **Generate barcodes**.

Generated barcodes are **EAN-13** numbers starting with **29** (the range kept for a shop's own products).
Every scanner reads them. Products that already have a barcode keep it.

**Print the labels**

Tick the products in **Products** (or **Select page**) and click **Print labels**, or use **Print label** on
one product's barcode. In the label window:

- **Printer and label size:** see the table below. The choice is remembered.
- **Show the price** is on by default (the till price; you can type a different price for this print).
- **Packed on** and **Best before**: type the dates for fresh goods; they print on every label.
- **Labels** per product, or **One label per item in stock**.
- **Test print** prints one sample label: check it scans at the till and nothing is cut off.
- **Print setup tips** shows what to choose in the browser's print window.

| What you print on | Choose | Notes |
|---|---|---|
| XP-80A with normal receipt paper | 80 mm receipt printer (XP-80A) | Labels 72 × 38 mm, one under the other with a cut line; cut with scissors and stick with tape. Tick **Cut after each label** to let the cutter separate them. |
| XP-80A with an 80 mm sticker roll | 80 mm receipt printer (XP-80A) | Peel-off stickers 72 mm wide. Use thermal sticker rolls made for receipt printers. |
| An office printer with A4 sticker sheets | A4 sticker sheet, 24 labels (70 × 37 mm) or 40 labels (48.5 × 25.4 mm) | Buy sheets of exactly that layout. Print one page on plain paper first and hold it against a sheet to check. |
| A label printer (for example Xprinter XP-365B or XP-420B) | 38 × 25, 40 × 30, 50 × 25, 50 × 30, 60 × 40 or 100 × 50 mm | Match the label roll loaded in the printer. Best for many small sticker labels. |

**Real small sticker labels need a label printer.** The XP-80A is a receipt printer: it prints 72 mm wide on
receipt paper or on 80 mm sticker rolls, but not on rolls of small separate labels. For shelf or product
stickers in sizes such as 38 × 25 mm, a label printer such as the **Xprinter XP-365B** (up to 80 mm wide,
thermal) or **XP-420B** (up to 108 mm) is the right device.

In the browser's print window for labels always choose **Margins: None** and **Scale: 100** (never "Fit to
page"), otherwise the barcode is shrunk and may not scan.

---

## Quick checklist

- [ ] Scanner: US keyboard, Enter suffix, scans into Notepad on a new line.
- [ ] Scanner: scanning in **Add product** moves to the product name.
- [ ] XP-80A: driver installed, paper 80(72.1) mm, cut at end of page, default printer on the till.
- [ ] Register paper width 80 mm; **Test receipt printer** shows both ends of the ruler.
- [ ] Cash drawer: "Open cash drawer" on in the printer driver.
- [ ] Optional: Chrome started with `--kiosk-printing` on the till.
- [ ] Labels: generate barcodes for products without one, print a **Test print**, scan it at the till.
