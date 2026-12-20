import { useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { useStateData } from '../../app/workspace';
import { Empty, Table } from '../../components';
import type { Row } from '../../lib/api';
import { money, text } from '../../lib/format';
import { shows } from '../../lib/rows';
import { ProductMark } from '../products/ProductMark';
import { useDebounced, usePaged } from './api';
import { LotDrawer } from './LotDrawer';
import { LoadMore, QueryState, SearchBox, StatusBadge, WarehouseFilter, qty } from './shared';

/** Server-paged lot list and lot drawer. */
export function LotsTab() {
  const { warehouses } = useStateData();
  return <LotsView warehouses={warehouses} />;
}

export function LotsView({ warehouses, scoped = false }: { warehouses: Row[]; scoped?: boolean }) {
  const [warehouseId, setWarehouseId] = useState('');
  const [status, setStatus] = useState('');
  const [expiry, setExpiry] = useState('');
  const [search, setSearch] = useState('');
  const [includeEmpty, setIncludeEmpty] = useState(false);
  const [sort, setSort] = useState<{ key: string; desc: boolean }>();
  const [lot, setLot] = useState<string>();
  const q = useDebounced(search);
  const { query, rows } = usePaged(scoped ? 'scoped-lots' : 'lots', '/inventory/lots', {
    warehouseId: !scoped || warehouses.some((w) => w.id === warehouseId) ? warehouseId : '',
    status,
    expiry,
    q,
    includeEmpty,
    sort: sort?.key,
    direction: sort ? (sort.desc ? 'desc' : 'asc') : undefined,
    limit: 50,
  });
  return (
    <>
      <div className="inv-toolbar">
        <div className="inv-filters">
          <SearchBox value={search} onChange={setSearch} placeholder="Search lot, item or SKU…" />
          <WarehouseFilter
            warehouses={warehouses}
            scoped={scoped}
            value={warehouseId}
            onChange={setWarehouseId}
          />
          <select aria-label="Quality status" value={status} onChange={(e) => setStatus(e.target.value)}>
            <option value="">Any status</option>
            <option value="RELEASED">Released</option>
            <option value="QUARANTINE">Quarantine</option>
            <option value="REJECTED">Rejected</option>
          </select>
          <select aria-label="Expiry date" value={expiry} onChange={(e) => setExpiry(e.target.value)}>
            <option value="">Any expiry</option>
            <option value="expired">Expired</option>
            <option value="expiring">Expiring in the next 30 days</option>
            <option value="undated">No expiry date</option>
          </select>
          <label className="inv-check">
            <input
              type="checkbox"
              checked={includeEmpty}
              onChange={(e) => setIncludeEmpty(e.target.checked)}
            />
            Include empty lots
          </label>
        </div>
      </div>
      <QueryState pending={query.isPending} error={query.error} retry={() => query.refetch()}>
        {!rows.length ? (
          <Empty
            title="No lots match these filters"
            body="Change the warehouse or clear a filter to see more lots."
          />
        ) : (
          <Table
            rows={rows}
            compact
            serverSort={{ value: sort, onChange: setSort }}
            pageSize={Math.max(rows.length, 1)}
            onRow={(r) => setLot(r.id)}
            columns={[
              {
                label: 'Material / product',
                render: (r) => (
                  <div className="product-cell">
                    <ProductMark kind={r.item} small />
                    <div className="cell-stack">
                      <strong>{text(r.item)}</strong>
                      <span>{text(r.sku)}</span>
                    </div>
                  </div>
                ),
              },
              {
                label: 'Lot',
                render: (r) => (
                  <div className="cell-stack">
                    <strong>{text(r.number)}</strong>
                    <span>
                      {!scoped &&
                        (r.source_lot ? `from ${text(r.source_lot)}` : text(r.source_type).toLowerCase())}
                      {!scoped && r.open_count ? ` · in ${text(r.open_count)}` : ''}
                    </span>
                  </div>
                ),
              },
              { label: 'Warehouse', key: 'warehouse' },
              { label: 'Expiry date', render: (r) => text(r.expiry_date) || '—' },
              { label: 'On hand', render: (r) => qty(r.quantity, r.uom) },
              { label: 'Reserved', render: (r) => qty(r.reserved, r.uom) },
              { label: 'Available', render: (r) => qty(r.available, r.uom) },
              ...(!scoped && shows(rows, 'value_amount')
                ? [{ label: 'Value', render: (r: Row) => money(r.value_amount) }]
                : []),
              { label: 'Status', render: (r) => <StatusBadge value={r.status} /> },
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
