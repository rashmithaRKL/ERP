/** One bit per dot, most significant dot first. ESC/POS and the LAN helper use the same layout. */
export type Raster = { width: 384 | 576; pixels: Uint8Array<ArrayBuffer> };

export function monochrome(rgba: Uint8ClampedArray) {
  const pixels = new Uint8Array(rgba.length / 32);
  for (let i = 0; i < rgba.length; i += 4) {
    // Alpha-composite onto white. Keep the anti-aliased edges of small type.
    const brightness = (rgba[i] * 3 + rgba[i + 1] * 6 + rgba[i + 2]) / 10;
    if ((255 - brightness) * rgba[i + 3] > 80 * 255) pixels[i >> 5] |= 128 >> ((i >> 2) & 7);
  }
  return pixels;
}

export function escPos({ width, pixels }: Raster) {
  const stride = width / 8;
  const rows = pixels.length / stride;
  if (!Number.isInteger(rows) || rows < 1 || rows > 16000) throw new Error('Invalid receipt dimensions.');
  const bytes = new Uint8Array(2 + pixels.length + 8 * Math.ceil(rows / 128) + 3);
  bytes.set([27, 64]);
  let offset = 2;
  for (let y = 0; y < rows; y += 128) {
    const height = Math.min(rows - y, 128);
    bytes.set([29, 118, 48, 0, stride, 0, height, 0], offset);
    bytes.set(pixels.subarray(y * stride, (y + height) * stride), offset + 8);
    offset += 8 + height * stride;
  }
  bytes.set([29, 86, 1], offset); // partial cut, never pulse the cash drawer
  return bytes;
}

/** Render only the application's escaped receipt document, preserving snapshots, scripts and copy marks. */
export async function rasterize(html: string, paper: number): Promise<Raster> {
  const { default: render } = await import('html2canvas');
  const width = paper === 58 ? 384 : 576;
  const frame = document.createElement('iframe');
  frame.setAttribute('aria-hidden', 'true');
  frame.setAttribute('sandbox', 'allow-same-origin');
  frame.style.cssText = 'position:fixed;left:-2000px;top:0;width:400px;height:600px;border:0';
  try {
    await new Promise<void>((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error('Receipt layout timed out.')), 8000);
      frame.onload = () => {
        clearTimeout(timer);
        resolve();
      };
      frame.srcdoc = html;
      document.body.appendChild(frame);
    });
    const doc = frame.contentDocument!;
    doc.querySelector('[data-driver-only]')?.remove();
    await doc.fonts.ready;
    const bounds = doc.body.getBoundingClientRect();
    const scale = width / bounds.width;
    const height = Math.ceil(bounds.height * scale);
    if (!height || height > 16000 || doc.body.scrollWidth > Math.ceil(bounds.width))
      throw new Error('This receipt does not fit. Use the browser print dialog.');
    const canvas = Object.assign(document.createElement('canvas'), { width, height });
    await render(doc.body, { canvas, scale, backgroundColor: '#fff', logging: false });
    const pixels = monochrome(canvas.getContext('2d')!.getImageData(0, 0, width, height).data);
    if (!pixels.some(Boolean)) throw new Error('The receipt preview is empty.');
    return { width, pixels };
  } finally {
    frame.remove();
  }
}
