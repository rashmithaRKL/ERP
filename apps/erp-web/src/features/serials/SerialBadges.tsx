import { labelState, text } from '../../lib/format';
import { coverageLabel } from './serials';

const TONES: Record<string, string> = {
  IN_STOCK: 'green',
  RESERVED: 'blue',
  SOLD: 'violet',
  RETURNED: 'amber',
  DEFECTIVE: 'red',
  SCRAPPED: 'gray',
};

/** A serial unit's status, as text and tone. */
export function SerialStatusBadge({ value }: { value: unknown }) {
  const code = text(value);
  return (
    <span className={`badge ${TONES[code] || 'gray'}`}>
      <i />
      {labelState(code)}
    </span>
  );
}

/** A warranty's coverage today (`coverage`, `days_left`, `void_reason` of the warranty row). */
export function CoverageBadge({ row }: { row: Record<string, unknown> }) {
  const { label, tone } = coverageLabel(row);
  return (
    <span className={`badge ${tone}`}>
      <i />
      {label}
    </span>
  );
}
