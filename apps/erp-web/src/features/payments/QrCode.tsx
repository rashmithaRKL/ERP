import { useMemo } from 'react';
import { qrEncode, qrPath } from '../../lib/qr';

/** A QR code drawn as SVG by our own encoder (V127; no third-party library or network call). */
export function QrCode({ value, size = 220, label }: { value: string; size?: number; label: string }) {
  const drawn = useMemo(() => {
    try {
      const matrix = qrEncode(value);
      return { path: qrPath(matrix), box: matrix.size + 8 };
    } catch {
      return null;
    }
  }, [value]);
  if (!drawn) return <p className="form-error">This code is too long to show as a QR code.</p>;
  return (
    <svg
      className="pay-qr"
      role="img"
      aria-label={label}
      width={size}
      height={size}
      viewBox={`0 0 ${drawn.box} ${drawn.box}`}
      shapeRendering="crispEdges"
    >
      <rect width={drawn.box} height={drawn.box} fill="#fff" />
      <path d={drawn.path} fill="#000" />
    </svg>
  );
}
