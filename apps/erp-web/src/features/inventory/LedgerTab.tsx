import { useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { useStateData } from '../../app/workspace';
import { Empty, Table } from '../../components';
import type { Row } from '../../lib/api';
import { labelState, money, num, text } from '../../lib/format';
import { shows } from '../../lib/rows';
import { useDebounced, usePaged } from './api';
import { LotDrawer } from './LotDrawer';
import { dateTime, Delta, LoadMore, QueryState, SearchBox, WarehouseFilter } from './shared';

/** The immutable stock ledger, server-paged, filtered by warehouse, item, reference, text and date range. */
export function LedgerTab() {
  const { warehouses, items } = useStateData();
  return <LedgerView warehouses={warehouses} items={items} />;
}

export function LedgerView({
  warehouses,
  items,
  scoped = false,
}: {
  warehouses: Row[];
  items?: Row[];
  scoped?: boolean;
}) {
  const [warehouseId, setWarehouseId] = useState('');
  const [itemId, setItemId] = useState('');
  const [reference, setReference] = useState('');
  const [search, setSearch] = useState('');
  const [from, setFrom] = useState('');
  const [to, setTo] = useState('');
  const [lot, setLot] = useState<string>();
  const q = useDebounced(search);
  const ref = useDebounced(reference);
  const { query, rows } = usePaged(scoped ? 'scoped-ledger' : 'ledger', '/inventory/ledger', {
    warehouseId: !scoped || warehouses.some((w) => w.id === warehouseId) ? warehouseId : '',
    itemId: scoped ? undefined : itemId,
    reference: scoped ? undefined : ref,
    q,
    from,
    to,
    limit: 50,
  });
  return (
    <>
      <div className="inv-toolbar">
        <div className="inv-filters">
          <SearchBox value={search} onChange={setSearch} placeholder="Search lot, item or reason…" />
          {!scoped && (
            <input
              aria-label="Reference"
              placeholder="Reference (e.g. ADJ-)"
              value={reference}
              onChange={(e) => setReference(e.target.value)}
            />
          )}

          <WarehouseFilter
            warehouses={warehouses}
            scoped={scoped}
            value={warehouseId}
            onChange={setWarehouseId}
          />
          {items && (
            <select aria-label="Item" value={itemId} onChange={(e) => setItemId(e.target.value)}>
              <option value="">All items</option>
              {items.map((i) => (
                <option key={i.id} value={i.id}>
                  {text(i.name)}
                </option>
              ))}
            </select>
          )}
          <label className="inv-date">
            <span>From</span>
            <input type="date" value={from} max={to || undefined} onChange={(e) => setFrom(e.target.value)} />
          </label>
          <label className="inv-date">
            <span>To</span>
            <input type="date" value={to} min={from || undefined} onChange={(e) => setTo(e.target.value)} />
          </label>
        </div>
      </div>
      <QueryState pending={query.isPending} error={query.error} retry={() => query.refetch()}>
        {scoped && !rows.length ? (
          <Empty
            title="No stock movements match these filters"
            body="Change the date range, warehouse or search to see more movements."
          />
        ) : (
          <Table
            rows={rows}
            compact
            pageSize={Math.max(rows.length, 1)}
            onRow={(r) => setLot(text(r.lot_id))}
            columns={[
              { label: 'When', render: (r) => dateTime(r.created_at) },
              {
                label: 'Item / lot',
                render: (r) => (
                  <div className="cell-stack">
                    <strong>{text(r.item)}</strong>
                    <span>{text(r.lot)}</span>
                  </div>
                ),
              },
              { label: 'Warehouse', key: 'warehouse' },
              { label: 'Movement', render: (r) => <Delta value={r.delta} uom={r.uom} /> },
              ...(!scoped
                ? [
                    ...(shows(rows, 'value_delta')
                      ? [
                          {
                            label: 'Value',
                            render: (r: Row) => (
                              <span className={num(r.value_delta) < 0 ? 'negative' : 'positive'}>
                                {money(r.value_delta)}
                              </span>
                            ),
                          },
                        ]
                      : []),
                    { label: 'Reference', key: 'reference' },
                  ]
                : []),
              { label: 'Reason', render: (r) => <span className="capitalize">{labelState(r.reason)}</span> },
              { label: 'By', key: 'actor' },
            ]}
          />
        )}
        <LoadMore query={query} count={rows.length} />
      </QueryState>
      <AnimatePresence>
        {lot && (
          <LotDrawer key={lot} id={lot} onClose={() => setLot(undefined)} onOpen={setLot} scoped={scoped} />
        )}
      </AnimatePresence>
    </>
  );
}
