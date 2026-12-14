import { useDeferredValue, useState } from 'react';
import type { FormEvent, ReactNode, RefObject } from 'react';
import { useQuery } from '@tanstack/react-query';
import {
  Cake,
  CakeSlice,
  CupSoda,
  Gift,
  LayoutGrid,
  Package,
  PartyPopper,
  Plus,
  ScanBarcode,
  Search,
  Tag,
  ToyBrick,
  Utensils,
  Wheat,
  Wrench,
} from 'lucide-react';
import type { LucideIcon } from 'lucide-react';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { text } from '../../lib/format';
import { POS, qs } from './api';
import { posMoney } from './money';
import { categoryIcon, categoryName, initials, keyCategories } from './sale';
import type { CategoryIcon } from './sale';

const ICONS: Record<CategoryIcon, LucideIcon> = {
  cake: Cake,
  bakery: CakeSlice,
  ingredients: Wheat,
  tools: Wrench,
  toys: ToyBrick,
  celebration: PartyPopper,
  packaging: Package,
  drinks: CupSoda,
  food: Utensils,
  gift: Gift,
  tag: Tag,
};

const FIRST_PAGE = 60;
const LAST_PAGE = 200;
const ALL = '';

/**
 * The product side of the sale screen (V90): the scan / search field, category chips (All = the register's priced
 * catalog, then the manager's quick-key categories) and a touch grid of product cards. Stock is the register
 * warehouse's available quantity.
 */
export function SaleCatalog({
  registerId,
  quickKeys,
  online,
  locked,
  query,
  onQuery,
  onScan,
  inputRef,
  onAdd,
  children,
}: {
  registerId: string;
  quickKeys: Row[];
  online: boolean;
  locked: boolean;
  query: string;
  onQuery: (value: string) => void;
  onScan: (event: FormEvent<HTMLFormElement>) => void;
  inputRef: RefObject<HTMLInputElement | null>;
  onAdd: (row: Row) => void;
  /** The quick actions under the grid. */
  children?: ReactNode;
}) {
  const [category, setCategory] = useState(ALL);
  const [limit, setLimit] = useState(FIRST_PAGE);
  const search = useDeferredValue(query.trim());
  const categories = keyCategories(quickKeys);
  const current = categories.includes(category) ? category : ALL;
  const catalog = useQuery({
    queryKey: [POS, 'catalog', registerId, search, limit],
    queryFn: ({ signal }) =>
      request<{ items: Row[] }>('/pos/catalog' + qs({ registerId, q: search, limit }), undefined, undefined, {
        signal,
      }),
    enabled: online && current === ALL,
  });
  const stock = new Map(
    (catalog.data?.items ?? []).map((row) => [`${text(row.item_id)}:${text(row.unit)}`, row.available]),
  );
  const needle = search.toLowerCase();
  const keys =
    current === ALL
      ? []
      : quickKeys.filter(
          (key) =>
            categoryName(key.category) === current &&
            (!needle || `${text(key.label)} ${text(key.sku)}`.toLowerCase().includes(needle)),
        );
  const items = catalog.data?.items ?? [];
  return (
    <section className="pos-sale-main" aria-label="Products">
      <form className="pos-sale-search" onSubmit={onScan} role="search">
        <label className="search-input pos-sale-search-field">
          <Search size={16} aria-hidden="true" />
          <span className="sr-only">Scan a barcode or search products by name or SKU</span>
          <input
            ref={inputRef}
            type="search"
            enterKeyHint="search"
            autoComplete="off"
            aria-keyshortcuts="F2"
            placeholder="Scan barcode or search by name / SKU (F2)"
            value={query}
            onChange={(event) => onQuery(event.target.value)}
            readOnly={locked}
          />
        </label>
        <button
          type="submit"
          className="button secondary pos-sale-scan"
          disabled={locked || !online}
          onClick={(event) => {
            if (query.trim()) return;
            event.preventDefault();
            inputRef.current?.focus();
          }}
          title="Scan or look up a barcode"
        >
          <ScanBarcode size={17} aria-hidden="true" />
          <span className="sr-only">Look up barcode</span>
        </button>
      </form>
      <div className="pos-sale-chips" role="group" aria-label="Product categories">
        <button
          type="button"
          aria-pressed={current === ALL}
          onClick={() => setCategory(ALL)}
          className="pos-sale-chip"
        >
          <LayoutGrid size={17} aria-hidden="true" /> All
        </button>
        {categories.map((name) => {
          const Icon = ICONS[categoryIcon(name)];
          return (
            <button
              type="button"
              key={name}
              aria-pressed={current === name}
              onClick={() => setCategory(name)}
              className="pos-sale-chip"
            >
              <Icon size={17} aria-hidden="true" /> {name}
            </button>
          );
        })}
      </div>
      <div className="pos-sale-grid-wrap">
        {!online && current === ALL && (
          <p className="pos-sale-muted" role="status">
            Reconnect to search the catalog. Quick-key categories still work and the cart stays on this
            device.
          </p>
        )}
        {catalog.isError && current === ALL && (
          <p className="pos-sale-notice error" role="alert">
            {catalog.error.message}
          </p>
        )}
        {online && current === ALL && catalog.isPending && (
          <p className="pos-sale-muted" role="status">
            Loading products…
          </p>
        )}
        <div className="pos-sale-grid">
          {current === ALL &&
            items.map((row) => (
              <ProductCard
                key={`${text(row.kind)}:${text(row.item_id || row.charge_code)}:${text(row.unit)}`}
                name={text(row.name)}
                sku={text(row.sku || row.charge_code)}
                unit={text(row.unit)}
                price={row.unit_price}
                openPrice={row.open_price === true}
                available={row.item_id ? row.available : undefined}
                disabled={locked}
                onAdd={() => onAdd(row)}
              />
            ))}
          {keys.map((key) => (
            <ProductCard
              key={key.id}
              name={text(key.label)}
              sku={text(key.sku || key.charge_code)}
              unit={text(key.unit)}
              price={key.unit_price}
              openPrice={key.open_price === true}
              available={key.item_id ? stock.get(`${text(key.item_id)}:${text(key.unit)}`) : undefined}
              disabled={locked || (key.unit_price == null && key.open_price !== true)}
              onAdd={() => onAdd(key)}
            />
          ))}
          {current === ALL && items.length >= limit && limit < LAST_PAGE && (
            <button type="button" className="pos-sale-more" onClick={() => setLimit(LAST_PAGE)}>
              <LayoutGrid size={30} aria-hidden="true" />
              <strong>More products</strong>
              <span>View more items</span>
            </button>
          )}
          {current === ALL && items.length >= LAST_PAGE && (
            <p className="pos-sale-more" role="note">
              <Search size={17} aria-hidden="true" />
              <strong>More products</strong>
              <span>Search by name or SKU to find the rest</span>
            </p>
          )}
        </div>
        {current === ALL && catalog.isSuccess && !items.length && (
          <p className="pos-sale-muted">
            {search
              ? 'No matching items. Press Enter to look the code up as a barcode.'
              : 'No items are priced on this register.'}
          </p>
        )}
        {current !== ALL && !keys.length && <p className="pos-sale-muted">No matching quick keys.</p>}
      </div>
      {children}
    </section>
  );
}

function ProductCard({
  name,
  sku,
  unit,
  price,
  openPrice,
  available,
  disabled,
  onAdd,
}: {
  name: string;
  sku: string;
  unit: string;
  price: unknown;
  openPrice: boolean;
  /** Available quantity in the register's warehouse; undefined for charges and quick keys not in the catalog page. */
  available: unknown;
  disabled: boolean;
  onAdd: () => void;
}) {
  const count = available === undefined || available === null ? null : Number(available);
  return (
    <button type="button" className="pos-card" disabled={disabled} onClick={onAdd}>
      <span className="pos-card-title">
        <span className="pos-card-thumb" aria-hidden="true">
          {initials(name)}
        </span>
        <span className="pos-card-name">
          <span className="sr-only">Add </span>
          {name}
        </span>
      </span>
      <span className="pos-card-sku">
        {sku && `SKU: ${sku}`}
        {sku && unit && ' · '}
        {unit}
      </span>
      <span className="pos-card-price">
        {openPrice ? 'Open price' : price == null ? 'No price' : posMoney(price)}
      </span>
      <span className="pos-card-foot">
        {count !== null && Number.isFinite(count) && (
          <span className={count > 0 ? 'pos-stock in' : 'pos-stock out'}>
            {count > 0 ? `In stock (${formatStock(count)})` : 'Out of stock'}
          </span>
        )}
        <span className="pos-card-add" aria-hidden="true">
          <Plus size={16} strokeWidth={2.6} />
        </span>
      </span>
    </button>
  );
}

const formatStock = (count: number) =>
  Number.isInteger(count)
    ? count.toLocaleString('en-LK')
    : count.toLocaleString('en-LK', { maximumFractionDigits: 3 });
