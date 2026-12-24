import { useState } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { LoaderCircle, Printer, Sparkles, X } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import type { Row } from '../../lib/api';
import { num, text } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import type { ItemFilters } from './itemMaster';
import { generateBarcodes, itemsWithoutBarcode } from './labelPrinting';
import type { GenerateResult } from './labelPrinting';
import type { LabelItem } from './ProductLabelDialog';

/** A list row as a label to print (its first base-unit barcode, '' when it has none). */
export const labelItem = (row: Row): LabelItem => ({
  id: text(row.id),
  barcode: text(row.label_barcode),
  name: text(row.name),
  sku: text(row.sku),
  unit: text(row.uom),
  uom: text(row.uom),
  available: row.available,
});

/** Rows of the selection that have no barcode at all (a carton-only barcode counts as one). */
export const withoutBarcode = (rows: Row[]) => rows.filter((r) => !num(r.barcodes) && !r.label_barcode);

/** The generation outcome as one line for the toast. */
export function generatedSummary(result: GenerateResult): string {
  const done = `${result.done.length} barcode${result.done.length === 1 ? '' : 's'} generated.`;
  if (!result.failed.length) return done;
  const first = result.failed[0];
  return `${done} ${result.failed.length} failed (${first.sku}: ${first.message}).`;
}

type Plan = { rows: Row[] | 'all'; count: number };

/**
 * The Products list's selection bar: print labels for the selected products, generate store EAN-13 barcodes for
 * those without one, or (with the "Products without barcode" filter) for every such product.
 */
export function ProductBulkBar({
  selected,
  filters,
  total,
  editable,
  onClear,
  onPrint,
  onPrintUnits,
  onGenerated,
}: {
  selected: Row[];
  filters: ItemFilters;
  /** Items matching the list's filters. */
  total: number;
  editable: boolean;
  onClear: () => void;
  onPrint: (items: LabelItem[]) => void;
  /** V122: print the unit labels (one per unit, each with its own code) of the selected unit-barcode products. */
  onPrintUnits?: (rows: Row[]) => void;
  /** New barcodes by item id (the selection keeps them, so labels print right away). */
  onGenerated: (codes: Map<string, string>) => void;
}) {
  const { notify } = useWorkspace();
  const qc = useQueryClient();
  const [plan, setPlan] = useState<Plan | null>(null);
  const [progress, setProgress] = useState<{ done: number; total: number } | null>(null);
  const missing = withoutBarcode(selected);
  const unitTracked = selected.filter((r) => r.serial_tracked === true);
  const allMissing = filters.barcode === 'none' && total > 0;
  if (!selected.length && !allMissing) return null;

  async function run(target: Plan) {
    setPlan(null);
    setProgress({ done: 0, total: target.count });
    try {
      const rows = target.rows === 'all' ? await itemsWithoutBarcode(filters) : target.rows;
      setProgress({ done: 0, total: rows.length });
      const result = await generateBarcodes(rows, newRequestKey(), (done, count) =>
        setProgress({ done, total: count }),
      );
      onGenerated(new Map(result.done.map((d) => [d.id, d.barcode])));
      notify(generatedSummary(result));
    } catch (e) {
      notify((e as Error).message);
    } finally {
      setProgress(null);
      await qc.invalidateQueries({ queryKey: ['items'] });
    }
  }

  return (
    <div className="product-bulk-bar" role="region" aria-label="Selected products">
      {progress ? (
        <span className="product-bulk-progress" aria-live="polite">
          <LoaderCircle className="spin" size={16} aria-hidden="true" /> Generating barcodes: {progress.done}{' '}
          of {progress.total}…
        </span>
      ) : plan ? (
        <>
          <span>
            Generate a new barcode (EAN-13) for {plan.count} product{plan.count === 1 ? '' : 's'}?
          </span>
          <button type="button" className="button primary small" onClick={() => void run(plan)}>
            Yes, generate
          </button>
          <button type="button" className="button secondary small" onClick={() => setPlan(null)}>
            Cancel
          </button>
        </>
      ) : (
        <>
          {selected.length > 0 && (
            <>
              <strong>{selected.length} selected</strong>
              <button
                type="button"
                className="button primary small"
                onClick={() => onPrint(selected.map(labelItem))}
              >
                <Printer size={14} aria-hidden="true" /> Print labels
              </button>
              {onPrintUnits && unitTracked.length > 0 && (
                <button
                  type="button"
                  className="button secondary small"
                  onClick={() => onPrintUnits(unitTracked)}
                >
                  <Printer size={14} aria-hidden="true" /> Print unit labels ({unitTracked.length})
                </button>
              )}
              {editable && missing.length > 0 && (
                <button
                  type="button"
                  className="button secondary small"
                  onClick={() => setPlan({ rows: missing, count: missing.length })}
                >
                  <Sparkles size={14} aria-hidden="true" /> Generate barcodes ({missing.length})
                </button>
              )}
              <button type="button" className="button secondary small" onClick={onClear}>
                <X size={14} aria-hidden="true" /> Clear
              </button>
            </>
          )}
          {editable && allMissing && (
            <button
              type="button"
              className="button secondary small"
              onClick={() => setPlan({ rows: 'all', count: total })}
            >
              <Sparkles size={14} aria-hidden="true" /> Generate barcodes for all {total} without one
            </button>
          )}
        </>
      )}
    </div>
  );
}
