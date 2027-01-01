import { afterEach, describe, expect, it, vi } from 'vitest';
import { escPos, monochrome, type Raster } from './raster';
import { choose, send } from './devices';
import { preference, savePrinter, printReceipt } from './printing';
import { printHtml } from '../../receivables/statement';

vi.mock('../../receivables/statement', () => ({ printHtml: vi.fn() }));
const raster: Raster = { width: 384, pixels: new Uint8Array(48) };
afterEach(() => {
  vi.unstubAllGlobals();
  vi.clearAllMocks();
});

describe('driverless POS printing', () => {
  it('packs black dots from left to right with transparent pixels white', () => {
    const image = new Uint8ClampedArray(32);
    image[3] = 255;
    image[31] = 255;
    expect([...monochrome(image)]).toEqual([129]);
  });
  it.each([384, 576] as const)('packs %i dots in two bands with a final partial cut', (width) => {
    const stride = width / 8;
    const bytes = escPos({ width, pixels: new Uint8Array(stride * 129) });
    expect([...bytes.slice(0, 10)]).toEqual([27, 64, 29, 118, 48, 0, stride, 0, 128, 0]);
    expect([...bytes.slice(10 + stride * 128, 18 + stride * 128)]).toEqual([29, 118, 48, 0, stride, 0, 1, 0]);
    expect([...bytes.slice(-3)]).toEqual([29, 86, 1]);
    expect(() => escPos({ width, pixels: new Uint8Array(1) })).toThrow();
  });
  it('sends to the selected USB printer, closes it even after a short write and never retries', async () => {
    const transferOut = vi.fn().mockResolvedValue({ bytesWritten: 1, status: 'ok' });
    const close = vi.fn();
    const device = {
      vendorId: 123,
      productId: 4,
      serialNumber: 'shop',
      open: vi.fn(),
      claimInterface: vi.fn(),
      close,
      transferOut,
      configuration: {
        interfaces: [
          {
            interfaceNumber: 2,
            alternate: {
              interfaceClass: 7,
              endpoints: [{ direction: 'out', type: 'bulk', endpointNumber: 3 }],
            },
          },
        ],
      },
    };
    vi.stubGlobal('navigator', { usb: { requestDevice: async () => device } });
    const p = await choose('usb');
    await expect(send(p, raster)).rejects.toThrow('Incomplete');
    expect(transferOut).toHaveBeenCalledExactlyOnceWith(3, escPos(raster));
    expect(close).toHaveBeenCalledOnce();
  });
  it('rejects ambiguous USB identities after reconnect', async () => {
    const d = { vendorId: 1, productId: 2, serialNumber: 'same' };
    vi.stubGlobal('navigator', { usb: { getDevices: async () => [d, d] } });
    await expect(send({ kind: 'usb', id: '[1,2,"same"]' }, raster)).rejects.toThrow('Reconnect');
  });
  it('writes BLE packets in order and disconnects', async () => {
    const write = vi.fn(),
      disconnect = vi.fn();
    const output = { properties: { write: true }, writeValueWithResponse: write };
    const gatt = {
      connect: async () => ({
        disconnect,
        getPrimaryService: async () => ({ getCharacteristic: async () => output }),
      }),
      disconnect,
    };
    vi.stubGlobal('navigator', { bluetooth: { requestDevice: async () => ({ id: 'shop', gatt }) } });
    await send(await choose('ble'), raster);
    expect(write.mock.calls.map(([chunk]) => chunk.length)).toEqual([20, 20, 20, 1]);
    expect(disconnect).toHaveBeenCalledOnce();
  });
  it('refuses to guess a paired serial printer and closes the selected port', async () => {
    const write = vi.fn(),
      close = vi.fn(),
      releaseLock = vi.fn();
    const port = { open: vi.fn(), close, writable: { getWriter: () => ({ write, releaseLock }) } };
    vi.stubGlobal('navigator', { serial: { requestPort: async () => port } });
    await expect(send({ kind: 'serial', id: 'other' }, raster)).rejects.toThrow('Reconnect');
    await send(await choose('serial'), raster);
    expect(write).toHaveBeenCalledWith(escPos(raster));
    expect(releaseLock).toHaveBeenCalledOnce();
    expect(close).toHaveBeenCalledOnce();
  });
  it('uses browser printing unless a tested preference was saved', async () => {
    let value = 'invalid';
    vi.stubGlobal('localStorage', {
      getItem: () => value,
      setItem: (_: string, v: string) => {
        value = v;
      },
    });
    expect(preference()).toBeNull();
    const saved = { kind: 'network', id: 'test', paper: 80 } as const;
    savePrinter(saved);
    expect(preference()).toEqual(saved);
    savePrinter(null);
    await printReceipt('receipt');
    expect(printHtml).toHaveBeenCalledExactlyOnceWith('receipt');
  });
});
