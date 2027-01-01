import { readDevice, writeDevice } from '../../../lib/browserStorage';
import { printHtml } from '../../receivables/statement';
import { send, type Target } from './devices';
import { rasterize } from './raster';

export type Printer = Target & { paper: 58 | 80 };
export function preference(): Printer | null {
  try {
    const p = JSON.parse(readDevice('receiptPrinter') || 'null');
    if (
      p &&
      ['usb', 'serial', 'ble', 'network'].includes(p.kind) &&
      typeof p.id === 'string' &&
      p.id &&
      [58, 80].includes(p.paper)
    )
      return p;
  } catch {
    /* Missing or unreadable preferences use the system print dialog. */
  }
  return null;
}
export function savePrinter(p: Printer | null) {
  const value = JSON.stringify(p);
  writeDevice('receiptPrinter', value);
  if (readDevice('receiptPrinter') !== value) throw new Error('Allow site storage to save printer settings.');
}

let busy = false;
export async function directPrint(printer: Printer, html: string) {
  if (busy) throw new Error('A receipt is still printing.');
  busy = true;
  try {
    const pixels = await rasterize(html, printer.paper);
    await send(printer, pixels);
  } finally {
    busy = false;
  }
}

/** A failed transport cannot roll back a sale, resend a payment, or automatically produce a duplicate. */
export async function printReceipt(html: string) {
  const p = preference();
  if (!p) return printHtml(html);
  try {
    const paper = new DOMParser()
      .parseFromString(html, 'text/html')
      .querySelector('meta[name="receipt-paper"]')
      ?.getAttribute('content');
    if (String(p.paper) !== paper) throw new Error('Receipt and printer paper widths differ.');
    await directPrint(p, html);
  } catch (error) {
    const message = error instanceof Error ? error.message : 'Printer unavailable.';
    if (
      window.confirm(
        message +
          '\nCheck the paper first. If nothing printed, open the system print dialog for this receipt?',
      )
    )
      printHtml(html);
  }
}
