import { Plus, Trash2 } from 'lucide-react';
import { LookupPicker } from '../../components';
import { text } from '../../lib/format';

export type EditorLine = { key: string; item_id: string; name: string; quantity: string };

let counter = 0;
export const newLine = (patch: Partial<EditorLine> = {}): EditorLine => ({
  key: `line-${++counter}`,
  item_id: '',
  name: '',
  quantity: '',
  ...patch,
});

/**
 * Products and quantities of a branch order, transfer, wholesale or standing order: a finished-good picker and a
 * quantity per row, a row added at the end and each row removable. Used products are hidden from the other pickers.
 */
export function LinesEditor({
  lines,
  onChange,
  disabled,
  label = 'Products',
}: {
  lines: EditorLine[];
  onChange: (lines: EditorLine[]) => void;
  disabled?: boolean;
  label?: string;
}) {
  const set = (key: string, patch: Partial<EditorLine>) =>
    onChange(lines.map((l) => (l.key === key ? { ...l, ...patch } : l)));
  return (
    <fieldset className="branch-lines" disabled={disabled}>
      <legend>{label}</legend>
      {lines.map((line, i) => (
        <div className="branch-line" key={line.key}>
          <LookupPicker
            kind="items"
            label={`Product ${i + 1}`}
            filter={{ type: 'FINISHED_GOOD', active: true }}
            value={line.item_id}
            exclude={(row) => row.id !== line.item_id && lines.some((l) => l.item_id === row.id)}
            onChange={(id, row) => set(line.key, { item_id: id, name: text(row?.name) })}
            placeholder="Search a product"
          />
          <input
            aria-label={`Quantity ${i + 1}`}
            inputMode="decimal"
            value={line.quantity}
            placeholder="Qty"
            onChange={(e) => set(line.key, { quantity: e.target.value })}
          />
          <button
            type="button"
            className="icon-button"
            aria-label={`Remove product ${i + 1}`}
            onClick={() => onChange(lines.filter((l) => l.key !== line.key))}
          >
            <Trash2 size={15} />
          </button>
        </div>
      ))}
      <button type="button" className="text-button" onClick={() => onChange([...lines, newLine()])}>
        <Plus size={13} />
        Add product
      </button>
    </fieldset>
  );
}
