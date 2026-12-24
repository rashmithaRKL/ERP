import { useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { useInfiniteQuery, useQueryClient } from '@tanstack/react-query';
import { PackageCheck, Printer, ScanBarcode, Search, Sparkles } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Table } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { text } from '../../lib/format';
import { INVENTORY } from '../inventory/api';
import { dateTime, LoadMore, QueryState } from '../inventory/shared';
import { SERIAL_ROLES } from './api';
import { SerialStatusBadge } from './SerialBadges';
import { SerialDrawer } from './SerialDrawer';
import type { SerialFormat } from './serials';
import { UnitLabelDialog, unitLabelProduct } from './UnitLabelDialog';
import { UnitScanDialog } from './UnitScanDialog';
import {
  MAX_CODES,
  UNIT_CODE_ROLES,
  generateAllLabel,
  labelUnit,
  summaryLine,
  unitCodeQuery,
  unitCodesPath,
} from './unitCodes';
import type { UnitCodePage } from './unitCodes';
import './serials.css';

type Filters = { status: string; printed: string; q: string };

/**
 * V122 "Unit barcodes" of a serial-tracked product: how many units have their own code, scan codes in or generate them
 * for the stock without one, print the labels one at a time, the selected ones, those never printed or all in stock,
 * and see each code's status, place, label printing and sale. `focus` (a code scanned in Products search) filters the
 * list to it and highlights it.
 */
export function UnitBarcodesPanel({ item, focus }: { item: Row; focus?: string }) {
  const workspace = useWorkspace();
  const { can, notify, openForm } = workspace;
  const qc = useQueryClient();
  const format: SerialFormat = item.serial_format === 'IMEI' ? 'IMEI' : 'ANY';
  const [filters, setFilters] = useState<Filters>({ status: '', printed: '', q: focus ?? '' });
  const [selected, setSelected] = useState<Set<string>>(() => new Set());
  const [scanning, setScanning] = useState(false);
  const [labels, setLabels] = useState<{
    units?: { id: string; code: string }[];
    scope?: 'not_printed' | 'in_stock';
  } | null>(null);
  const [open, setOpen] = useState<string>();
  const [busy, setBusy] = useState('');
  const product = unitLabelProduct(item);
  const query = useInfiniteQuery({
    queryKey: [INVENTORY, 'unit-codes', item.id, filters],
    queryFn: ({ pageParam }) =>
      request<UnitCodePage>(
        unitCodesPath(item.id) +
          unitCodeQuery({
            status: filters.status,
            printed: filters.printed,
            q: filters.q.trim(),
            limit: 100,
            after: pageParam,
          }),
      ),
    initialPageParam: '',
    getNextPageParam: (last: UnitCodePage) => last.next || undefined,
  });
  const rows = query.data?.pages.flatMap((p) => p.items) ?? [];
  const summary = query.data?.pages[0]?.summary;
  const withoutCode = Number(summary?.without_code ?? 0);
  const notPrinted = Number(summary?.not_printed ?? 0);
  const inStock = Number(summary?.statuses?.IN_STOCK ?? 0);
  const mayAdd = can(...UNIT_CODE_ROLES.add);
  const mayPrint = can(...UNIT_CODE_ROLES.print);
  const mayCheck = can(...SERIAL_ROLES.status);
  const shown = (code: unknown) => !!focus && text(code) === focus.toUpperCase();

  async function refresh() {
    await qc.invalidateQueries({ queryKey: [INVENTORY] });
    await qc.invalidateQueries({ queryKey: ['items'] });
  }

  function generate(count?: number) {
    const places = (summary?.locations ?? []).filter((l) => Number(l.without_code) > 0);
    openForm({
      title: `Generate unit barcodes for ${text(item.sku)}`,
      description:
        'Each unit in stock without a code gets a new in-store barcode (EAN-13, starting with 29), unique in your shop. ' +
        'No stock is added. Print the labels next.',
      submit: 'Generate codes',
      fields: [
        ...(places.length > 1
          ? [
              {
                name: 'warehouseId',
                label: 'Location',
                type: 'select',
                optional: true,
                defaultValue: '',
                options: [
                  { value: '', label: `Any location (${withoutCode} without a code)` },
                  ...places.map((p) => ({
                    value: p.warehouse_id,
                    label: `${p.warehouse_name} (${Number(p.without_code)} without a code)`,
                  })),
                ],
              },
            ]
          : []),
        {
          name: 'count',
          label: 'How many codes',
          type: 'number',
          min: '1',
          step: '1',
          optional: true,
          defaultValue: count ? String(count) : '',
          hint: `Empty: one for every unit without a code (up to ${MAX_CODES} at a time).`,
        },
      ],
      run: async (values, key) => {
        const n = values.count?.trim() ? Number(values.count) : null;
        if (n !== null && (!Number.isInteger(n) || n < 1 || n > MAX_CODES))
          throw new Error(`Enter a whole number from 1 to ${MAX_CODES}, or leave it empty for all.`);
        const result = await request<{ count: number; withoutCode: number }>(
          `${unitCodesPath(item.id)}/generate`,
          { warehouseId: values.warehouseId || null, count: n },
          key,
        );
        await refresh();
        notify(
          `${result.count} unit barcode${result.count === 1 ? '' : 's'} generated for ${text(item.sku)}. Print their labels next.`,
        );
        return result;
      },
    });
  }

  async function backInStock(row: Row) {
    setBusy(row.id);
    try {
      await request(`/serials/units/${encodeURIComponent(row.id)}/status`, {
        status: 'IN_STOCK',
        note: 'Checked after the return: back in stock',
      });
      await refresh();
      notify(`${text(row.code)} is back in stock and can be sold again.`);
    } catch (err) {
      notify((err as Error).message);
    } finally {
      setBusy('');
    }
  }

  function toggle(id: string, on: boolean) {
    setSelected((current) => {
      const next = new Set(current);
      if (on) next.add(id);
      else next.delete(id);
      return next;
    });
  }

  const selectedUnits = rows.filter((r) => selected.has(r.id)).map(labelUnit);

  return (
    <div className="drawer-section unit-barcodes">
      <h3>
        <span>
          <ScanBarcode size={14} aria-hidden="true" />{' '}
          {format === 'IMEI' ? 'Registered units' : 'Unit barcodes'}
        </span>
      </h3>
      <p className="unit-summary" aria-live="polite">
        {summaryLine(summary)}
      </p>
      {withoutCode > 0 && (
        <div className="unit-warning" role="status">
          <span>
            {withoutCode} {text(item.uom)} in stock {withoutCode === 1 ? 'has' : 'have'} no unit barcode yet:
            they cannot be scanned at the till until they get one.
          </span>
          {mayAdd && format === 'ANY' && (
            <button type="button" className="button primary small" onClick={() => generate()}>
              <Sparkles size={13} /> {generateAllLabel(withoutCode)}
            </button>
          )}
        </div>
      )}
      <div className="unit-actions">
        {mayAdd && (
          <button type="button" className="button secondary small" onClick={() => setScanning(true)}>
            <ScanBarcode size={13} /> Scan codes
          </button>
        )}
        {mayAdd && format === 'ANY' && (
          <button
            type="button"
            className="button secondary small"
            disabled={withoutCode < 1}
            onClick={() => generate()}
          >
            <Sparkles size={13} /> Generate…
          </button>
        )}
        {mayPrint && (
          <>
            <button
              type="button"
              className="button secondary small"
              disabled={notPrinted < 1}
              onClick={() => setLabels({ scope: 'not_printed' })}
            >
              <Printer size={13} /> Print not yet printed ({notPrinted})
            </button>
            <button
              type="button"
              className="button secondary small"
              disabled={inStock < 1}
              onClick={() => setLabels({ scope: 'in_stock' })}
            >
              <Printer size={13} /> Print all in stock ({inStock})
            </button>
            <button
              type="button"
              className="button secondary small"
              disabled={!selectedUnits.length}
              onClick={() => setLabels({ units: selectedUnits })}
            >
              <Printer size={13} /> Print selected ({selectedUnits.length})
            </button>
          </>
        )}
      </div>
      <div className="unit-filters">
        <label className="field">
          <span>Status</span>
          <select
            value={filters.status}
            onChange={(e) => setFilters((f) => ({ ...f, status: e.target.value }))}
          >
            <option value="">All</option>
            <option value="IN_STOCK">In stock</option>
            <option value="SOLD">Sold</option>
            <option value="RETURNED">Returned (to check)</option>
            <option value="RESERVED">On a transfer</option>
            <option value="DEFECTIVE">Defective</option>
            <option value="SCRAPPED">Scrapped</option>
          </select>
        </label>
        <label className="field">
          <span>Label</span>
          <select
            value={filters.printed}
            onChange={(e) => setFilters((f) => ({ ...f, printed: e.target.value }))}
          >
            <option value="">Printed or not</option>
            <option value="no">Not yet printed</option>
            <option value="yes">Printed</option>
          </select>
        </label>
        <label className="field unit-search">
          <span>Code</span>
          <span className="unit-search-box">
            <Search size={13} aria-hidden="true" />
            <input
              value={filters.q}
              placeholder="Any part of the code"
              aria-label="Search unit codes"
              onChange={(e) => setFilters((f) => ({ ...f, q: e.target.value }))}
            />
          </span>
        </label>
      </div>
      <QueryState pending={query.isPending} error={query.error} retry={() => query.refetch()}>
        {rows.length ? (
          <>
            <Table
              compact
              label={`Unit barcodes of ${text(item.sku)}`}
              pageSize={Math.max(rows.length, 1)}
              rows={rows}
              onRow={(r) => setOpen(r.id)}
              columns={[
                {
                  label: 'Select',
                  className: 'product-select-cell',
                  render: (r) => (
                    <input
                      type="checkbox"
                      aria-label={`Select ${text(r.code)}`}
                      checked={selected.has(r.id)}
                      onClick={(e) => e.stopPropagation()}
                      onChange={(e) => toggle(r.id, e.target.checked)}
                    />
                  ),
                },
                {
                  label: 'Code',
                  render: (r) => (
                    <code className={shown(r.code) ? 'unit-focus' : undefined}>{text(r.code)}</code>
                  ),
                },
                { label: 'Status', render: (r) => <SerialStatusBadge value={r.status} /> },
                {
                  label: 'Location',
                  render: (r) => text(r.warehouse_name) || (r.status === 'SOLD' ? 'Sold' : '—'),
                },
                {
                  label: 'Label',
                  render: (r) =>
                    r.printed_at ? (
                      <span title={`Printed ${text(r.print_count)} time(s)`}>
                        {dateTime(r.printed_at)}
                        {Number(r.print_count) > 1 ? ` · ×${text(r.print_count)}` : ''}
                      </span>
                    ) : (
                      <span className="muted">Not printed</span>
                    ),
                },
                {
                  label: 'Sold',
                  render: (r) =>
                    r.sold_on ? `${text(r.sold_on)}${r.sale_number ? ` · ${text(r.sale_number)}` : ''}` : '—',
                },
                {
                  label: '',
                  render: (r) => (
                    <span className="unit-row-actions">
                      {mayPrint && (
                        <button
                          type="button"
                          className="button secondary small"
                          aria-label={`Print the label of ${text(r.code)}`}
                          onClick={(e) => {
                            e.stopPropagation();
                            setLabels({ units: [labelUnit(r)] });
                          }}
                        >
                          <Printer size={13} />
                        </button>
                      )}
                      {mayCheck && r.status === 'RETURNED' && (
                        <button
                          type="button"
                          className="button secondary small"
                          disabled={busy === r.id}
                          onClick={(e) => {
                            e.stopPropagation();
                            void backInStock(r);
                          }}
                        >
                          <PackageCheck size={13} /> Back in stock
                        </button>
                      )}
                    </span>
                  ),
                },
              ]}
            />
            <LoadMore query={query} count={rows.length} />
          </>
        ) : (
          <p className="muted inv-small">
            {filters.status || filters.printed || filters.q
              ? 'No unit codes match.'
              : format === 'IMEI'
                ? 'No IMEI numbers registered yet. Scan them here or register them on received lots in Inventory → Serials.'
                : 'No unit codes yet. Scan the labels the units already carry, or generate codes and print them.'}
          </p>
        )}
      </QueryState>
      <AnimatePresence>
        {scanning && (
          <UnitScanDialog
            item={{ id: item.id, sku: text(item.sku), name: text(item.name), uom: text(item.uom) }}
            format={format}
            summary={summary}
            onSaved={(count) => {
              setScanning(false);
              void refresh();
              notify(`${count} unit code${count === 1 ? '' : 's'} saved for ${text(item.sku)}.`);
            }}
            onClose={() => setScanning(false)}
          />
        )}
        {labels && (
          <UnitLabelDialog
            products={[product]}
            units={labels.units}
            scope={labels.scope}
            onPrinted={() => {
              setSelected(new Set());
              void refresh();
            }}
            onClose={() => setLabels(null)}
          />
        )}
        {open && <SerialDrawer key={open} id={open} onClose={() => setOpen(undefined)} />}
      </AnimatePresence>
    </div>
  );
}
