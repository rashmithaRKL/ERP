import { pairNetwork, sendNetwork } from './network';
import { escPos, type Raster } from './raster';

export type Kind = 'usb' | 'ble' | 'serial' | 'network';
export type Target = { kind: Kind; id: string };
export const names = {
  network: 'Printer bridge',
  usb: 'USB in browser',
  ble: 'Bluetooth LE in browser',
  serial: 'Bluetooth Classic in browser',
};
const reselect = 'Reconnect the printer with the Printer button.';
let usb: USBDevice | undefined;
let ble: BluetoothDevice | undefined;
let serial: SerialPort | undefined;
let serialId = '';
let usbId = '';

// Common transparent UART services on ESC/POS Bluetooth LE printers.
const profiles: [BluetoothServiceUUID, BluetoothCharacteristicUUID][] = [
  [0xff00, 0xff02],
  [0xffe0, 0xffe1],
  [0x18f0, 0x2af1],
  [0xfff0, 0xfff2],
  ['6e400001-b5a3-f393-e0a9-e50e24dcca9e', '6e400002-b5a3-f393-e0a9-e50e24dcca9e'],
];
const identity = (d: USBDevice) =>
  d.serialNumber ? JSON.stringify([d.vendorId, d.productId, d.serialNumber]) : '';

export function available(kind: Kind) {
  return (
    kind === 'network' ||
    (typeof navigator !== 'undefined' && !!navigator[kind === 'ble' ? 'bluetooth' : kind])
  );
}

export async function choose(kind: Kind, savedId?: string): Promise<Target> {
  if (!available(kind)) throw new Error('This browser cannot connect directly. Try Chrome or Edge.');
  if (kind === 'network') return { kind, id: await pairNetwork(savedId) };
  if (kind === 'usb') {
    usb = await navigator.usb.requestDevice({ filters: [{ classCode: 7 }] });
    usbId = identity(usb) || crypto.randomUUID();
    return { kind, id: usbId };
  }
  if (kind === 'serial') {
    serial = await navigator.serial.requestPort({ filters: [{ bluetoothServiceClassId: 0x1101 }] });
    serialId = crypto.randomUUID();
    return { kind, id: serialId };
  }
  ble = await navigator.bluetooth.requestDevice({
    acceptAllDevices: true,
    optionalServices: profiles.map(([service]) => service),
  });
  return { kind, id: ble.id };
}

async function writeUsb(id: string, bytes: Uint8Array<ArrayBuffer>) {
  const matches =
    usb && id === usbId ? [usb] : (await navigator.usb.getDevices()).filter((d) => identity(d) === id);
  if (matches.length !== 1) throw new Error(reselect);
  const device = matches[0];
  await device.open();
  try {
    if (!device.configuration) await device.selectConfiguration(device.configurations[0].configurationValue);
    const iface = device.configuration?.interfaces.find((i) => i.alternate.interfaceClass === 7);
    const out = iface?.alternate.endpoints.find((e) => e.direction === 'out' && e.type === 'bulk');
    if (!iface || !out) throw new Error('No writable USB printer interface.');
    await device.claimInterface(iface.interfaceNumber);
    for (let i = 0; i < bytes.length; i += 4096) {
      const chunk = bytes.subarray(i, i + 4096);
      const result = await device.transferOut(out.endpointNumber, chunk);
      if (result.status !== 'ok' || result.bytesWritten !== chunk.length)
        throw new Error('Incomplete USB print.');
    }
  } finally {
    await device.close();
  }
}

async function writeBluetooth(id: string, bytes: Uint8Array<ArrayBuffer>) {
  const device = ble?.id === id ? ble : (await navigator.bluetooth.getDevices?.())?.find((d) => d.id === id);
  if (!device?.gatt) throw new Error(reselect);
  const server = await device.gatt.connect();
  try {
    for (const [service, characteristic] of profiles) {
      const output = await server
        .getPrimaryService(service)
        .then((s) => s.getCharacteristic(characteristic))
        .catch(() => undefined);
      if (!output || !(output.properties.write || output.properties.writeWithoutResponse)) continue;
      for (let i = 0; i < bytes.length; i += 20) {
        const chunk = bytes.subarray(i, i + 20);
        if (output.properties.write) await output.writeValueWithResponse(chunk);
        else {
          await output.writeValueWithoutResponse(chunk);
          await new Promise((resolve) => setTimeout(resolve, 12));
        }
      }
      return;
    }
    throw new Error('No supported Bluetooth receipt service found.');
  } finally {
    server.disconnect();
  }
}

async function writeSerial(id: string, bytes: Uint8Array<ArrayBuffer>) {
  const port = serial;
  // Web Serial exposes the SPP service, but no stable printer identity. Never pick another paired port.
  if (!port || id !== serialId) throw new Error(reselect);
  await port.open({ baudRate: 9600 });
  try {
    const writer = port.writable?.getWriter();
    if (!writer) throw new Error(reselect);
    try {
      await writer.write(bytes);
    } finally {
      writer.releaseLock();
    }
  } finally {
    await port.close();
  }
}

export async function send(target: Target, raster: Raster) {
  if (!available(target.kind)) throw new Error(reselect);
  switch (target.kind) {
    case 'network':
      return sendNetwork(target.id, raster);
    case 'usb':
      return writeUsb(target.id, escPos(raster));
    case 'ble':
      return writeBluetooth(target.id, escPos(raster));
    case 'serial':
      return writeSerial(target.id, escPos(raster));
  }
}
