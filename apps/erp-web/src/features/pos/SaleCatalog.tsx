import { useDeferredValue, useRef, useState } from 'react';
import type { FormEvent, KeyboardEvent, ReactNode, RefObject } from 'react';
import { useQuery } from '@tanstack/react-query';
import {
  ArrowLeft,
  Cake,
  CakeSlice,
  CupSoda,
  Flame,
  Gift,
  History,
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
import { Overlay } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { text } from '../../lib/format';
import { POS, qs } from './api';
import {
  categoryTree,
  groupVariants,
  inCategory,
  mergeResults,
  packLabel,
  pickVariant,
  rowKey,
  stockOf,
  stockText,
  variantOf,
} from './catalogBrowse';
import type { Details, ProductGroup, Stock } from './catalogBrowse';
import { useInsights, useItemDetails } from './insights';
import { posMoney } from './money';
import { categoryIcon, categoryName, keyCategories, QUICK_KEYS } from './sale';
import { ProductThumb, tilePhotos } from './ProductThumb';
import type { CategoryIcon } from './sale';
import { splitQuantity } from './scanner';
import { searchPack } from './offlineTill/core';
import './pos-till.css';
import { useLocale } from '../i18n/LocaleProvider';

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

/** What the product side shows: everything, a shortcut list, a product category (and subcategory), or a quick-key group. */
type View =
  | { kind: 'all' }
  | { kind: 'recent' }
  | { kind: 'frequent' }
  | { kind: 'category'; name: string; sub: string }
  | { kind: 'keys'; name: string };

const ALL: View = { kind: 'all' };

// A shift can change while this is visible. Its query never carries into the live checkout.
export function BrowseCatalog({ registerId, quickKeys }: { registerId: string; quickKeys: Row[] }) {
  const [query, onQuery] = useState('');
  const inputRef = useRef<HTMLInputElement>(null);
  return (
    <SaleCatalog
      registerId={registerId}
      quickKeys={quickKeys}
      online
      locked={false}
      query={query}
      onQuery={onQuery}
      inputRef={inputRef}
      browseOnly
    />
  );
}

type CatalogActions =
  | { browseOnly: true; onScan?: never; onAdd?: never }
  | { browseOnly?: false; onScan: (event: FormEvent<HTMLFormElement>) => void; onAdd: (row: Row) => void };

/**
 * The product side of the sale screen (V90, Bakery POS Phase 2): the scan / search field with instant results and
 * keyboard navigation (↑ ↓ choose, Enter adds), the cashier's recent items and the register's top sellers,
 * product categories with subcategories, quick-key groups, and a touch grid with one tile per product family (a
 * family with sizes, colours, flavours or packs opens a picker). Tiles show live stock: what checkout can sell today
 * (expired lots and reservations excluded), low against the reorder level, out, or expired only.
 */
export function SaleCatalog({
  browseOnly,
  registerId,
  quickKeys,
  online,
  offlineItems,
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
  /** V123: offline, the till's offline pack (browsed and searched on the device). */
  offlineItems?: Row[];
  locked: boolean;
  query: string;
  onQuery: (value: string) => void;
  inputRef: RefObject<HTMLInputElement | null>;
  /** The quick actions under the grid. */
  children?: ReactNode;
} & CatalogActions) {
  const { t } = useLocale();
  const [view, setView] = useState<View>(ALL);
  const [limit, setLimit] = useState(FIRST_PAGE);
  const [active, setActive] = useState(-1);
  const [picking, setPicking] = useState<ProductGroup | null>(null);
  const prefix = browseOnly ? null : splitQuantity(query).quantity;
  const term = browseOnly ? query.trim() : splitQuantity(query).rest;
  const search = useDeferredValue(term);
  // The register's catalog page (also the source of instant results while the server search runs).
  const base = useQuery({
    queryKey: [POS, 'catalog', registerId, '', limit],
    queryFn: ({ signal }) =>
      request<{ items: Row[] }>('/pos/catalog' + qs({ registerId, limit }), undefined, undefined, { signal }),
    enabled: online,
  });
  const searched = useQuery({
    queryKey: [POS, 'catalog', registerId, search, LAST_PAGE],
    queryFn: ({ signal }) =>
      request<{ items: Row[] }>(
        '/pos/catalog' + qs({ registerId, q: search, limit: LAST_PAGE }),
        undefined,
        undefined,
        {
          signal,
        },
      ),
    enabled: online && !!search,
  });
  const insights = useInsights(registerId, online);
  const offlineRows = online ? undefined : offlineItems;
  const baseRows = offlineRows ? offlineRows.slice(0, limit) : (base.data?.items ?? []);
  const searching = !!term;
  const results = !searching
    ? []
    : offlineRows
      ? searchPack(offlineRows, term)
      : mergeResults(baseRows, search === term ? searched.data?.items : undefined, term);
  const detailIds = [
    ...baseRows,
    ...quickKeys,
    ...(insights.data?.recent ?? []),
    ...(insights.data?.frequent ?? []),
  ]
    .map((row) => text(row.item_id))
    .filter(Boolean);
  const details = useItemDetails(registerId, detailIds, online);

  const tree = categoryTree(baseRows, details);
  const keyGroups = keyCategories(quickKeys).filter((name) => !tree.some((node) => node.name === name));
  const current: View =
    view.kind === 'category' && !tree.some((n) => n.name === view.name)
      ? ALL
      : view.kind === 'keys' && !keyGroups.includes(view.name)
        ? ALL
        : view;
  const node = current.kind === 'category' ? tree.find((n) => n.name === current.name) : undefined;

  /** Rows of the current view (search wins over the chosen chip). */
  let rows: Row[];
  if (searching) rows = results;
  else if (current.kind === 'recent') rows = insights.data?.recent ?? [];
  else if (current.kind === 'frequent') rows = insights.data?.frequent ?? [];
  else if (current.kind === 'category') rows = inCategory(baseRows, details, current.name, current.sub);
  else if (current.kind === 'keys')
    rows = quickKeys.filter((key) => categoryName(key.category) === current.name);
  else rows = baseRows;
  // Search results and shortcut lists show each entry; browsing groups a family into one tile.
  const grouped = !browseOnly && !searching && (current.kind === 'all' || current.kind === 'category');
  const tiles: ProductGroup[] = grouped
    ? groupVariants(rows, details)
    : rows.map((row) => ({ key: rowKey(row), name: text(row.name || row.label), rows: [row], axes: [] }));
  const selected = active >= 0 && active < tiles.length ? active : -1;
  const stockByKey = new Map(baseRows.map((row) => [rowKey(row), row.available]));
  const photoOf = tilePhotos([...baseRows, ...(searched.data?.items ?? [])]);
  const photos = tiles.map((group) => photoOf(group.rows));
  const media = photos.some(Boolean);

  function choose(group: ProductGroup) {
    if (browseOnly) return;
    if (group.rows.length === 1) onAdd(group.rows[0]);
    else setPicking(group);
    setActive(-1);
  }

  function keyDown(event: KeyboardEvent<HTMLInputElement>) {
    if (!tiles.length) return;
    if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
      event.preventDefault();
      const step = event.key === 'ArrowDown' ? 1 : -1;
      setActive((index) => Math.min(tiles.length - 1, Math.max(-1, index + step)));
    }
  }

  function submit(event: FormEvent<HTMLFormElement>) {
    if (browseOnly) return event.preventDefault();
    if (selected >= 0 && tiles[selected]) {
      event.preventDefault();
      choose(tiles[selected]);
      return;
    }
    onScan(event);
  }

  const showView = (next: View) => {
    setView(next);
    setActive(-1);
  };
  const loading = online && (searching ? searched.isPending && !results.length : base.isPending);
  const failed = searching
    ? searched.error
    : current.kind === 'recent' || current.kind === 'frequent'
      ? insights.error
      : base.error;
  const listId = 'pos-sale-results';

  return (
    <section className="pos-sale-main" aria-label={t('Products')}>
      <form className="pos-sale-search" onSubmit={submit} role="search">
        <label className="search-input pos-sale-search-field">
          <Search size={16} aria-hidden="true" />
          <span className="sr-only">
            {browseOnly
              ? t('Search products by name, SKU or brand')
              : t('Scan a barcode or search products by name, SKU, barcode or brand')}
          </span>
          <input
            ref={inputRef}
            type="search"
            enterKeyHint="search"
            autoComplete="off"
            role={browseOnly ? undefined : 'combobox'}
            aria-expanded={browseOnly ? undefined : searching && tiles.length > 0}
            aria-controls={listId}
            aria-activedescendant={selected >= 0 ? `pos-tile-${selected}` : undefined}
            aria-keyshortcuts={browseOnly ? undefined : 'F2'}
            placeholder={
              browseOnly
                ? t('Search products by name, SKU or brand')
                : t('Scan, or search name / SKU / brand (F2) · 6* for six')
            }
            value={query}
            onChange={(event) => {
              onQuery(event.target.value);
              setActive(-1);
            }}
            onKeyDown={browseOnly ? undefined : keyDown}
            readOnly={locked}
          />
        </label>
        {prefix && (
          <span className="pos-till-qty" role="status" aria-live="polite">
            × {prefix}
            <span className="sr-only"> {t('for the next item added')}</span>
          </span>
        )}
        {!browseOnly && (
          <button
            type="submit"
            className="button secondary pos-sale-scan"
            disabled={locked || (!online && !offlineRows)}
            onClick={(event) => {
              if (term) return;
              event.preventDefault();
              inputRef.current?.focus();
            }}
            title={t('Scan or look up a barcode')}
          >
            <ScanBarcode size={17} aria-hidden="true" />
            <span className="sr-only">{t('Look up barcode')}</span>
          </button>
        )}
      </form>
      <div className="pos-sale-chips" role="group" aria-label={t('Product categories')}>
        <Chip pressed={!searching && current.kind === 'all'} onClick={() => showView(ALL)} icon={LayoutGrid}>
          {t('All')}
        </Chip>
        <Chip
          pressed={!searching && current.kind === 'recent'}
          onClick={() => showView({ kind: 'recent' })}
          icon={History}
        >
          {t('Recent')}
        </Chip>
        <Chip
          pressed={!searching && current.kind === 'frequent'}
          onClick={() => showView({ kind: 'frequent' })}
          icon={Flame}
        >
          {t('Top sellers')}
        </Chip>
        {tree.map((category) => (
          <Chip
            key={`c:${category.name}`}
            pressed={!searching && current.kind === 'category' && current.name === category.name}
            onClick={() => showView({ kind: 'category', name: category.name, sub: '' })}
            icon={ICONS[categoryIcon(category.name)]}
          >
            {category.name}
          </Chip>
        ))}
        {keyGroups.map((name) => (
          <Chip
            key={`k:${name}`}
            pressed={!searching && current.kind === 'keys' && current.name === name}
            onClick={() => showView({ kind: 'keys', name })}
            icon={ICONS[categoryIcon(name)]}
          >
            {name === QUICK_KEYS ? t(QUICK_KEYS) : name}
          </Chip>
        ))}
      </div>
      {!searching && current.kind === 'category' && node && node.subcategories.length > 0 && (
        <div
          className="pos-till-subcats"
          role="group"
          aria-label={t('{category} subcategories', { category: node.name })}
        >
          <button
            type="button"
            className="pos-till-subcat"
            aria-pressed={!current.sub}
            onClick={() => showView({ ...current, sub: '' })}
          >
            {current.sub ? <ArrowLeft size={14} aria-hidden="true" /> : null}
            {t('All {category}', { category: node.name })}
            <small>{node.count}</small>
          </button>
          {node.subcategories.map((sub) => (
            <button
              type="button"
              key={sub.name}
              className="pos-till-subcat"
              aria-pressed={current.sub === sub.name}
              onClick={() => showView({ ...current, sub: sub.name })}
            >
              {sub.name}
              <small>{sub.count}</small>
            </button>
          ))}
        </div>
      )}
      <div className="pos-sale-grid-wrap">
        {!online && !offlineRows && (current.kind !== 'keys' || searching) && (
          <p className="pos-sale-muted" role="status">
            {t(
              'Reconnect to search the catalog. Quick-key categories still work and the cart stays on this device.',
            )}
          </p>
        )}
        {failed && (
          <p className="pos-sale-notice error" role="alert">
            {failed.message}
          </p>
        )}
        {loading && (
          <p className="pos-sale-muted" role="status">
            {t('Loading products…')}
          </p>
        )}
        <div
          className="pos-sale-grid"
          id={listId}
          role={searching && !browseOnly ? 'listbox' : undefined}
          aria-label={searching && !browseOnly ? t('Search results') : undefined}
        >
          {tiles.map((group, index) => {
            const row = group.rows[0];
            const key = current.kind === 'keys' && !searching ? text(row.id) : group.key;
            const stockRow =
              current.kind === 'keys' && !searching && row.item_id
                ? { ...row, available: stockByKey.get(rowKey({ ...row, kind: 'ITEM' })) ?? null }
                : row;
            const stock = group.rows.length === 1 ? stockOf(stockRow, details) : familyStock(group, details);
            const unpriced = row.unit_price == null && row.open_price !== true;
            return (
              <ProductCard
                key={key}
                id={`pos-tile-${index}`}
                active={index === selected}
                option={searching}
                name={group.name || text(row.name || row.label)}
                photo={photos[index]}
                media={media}
                sku={group.rows.length === 1 ? text(row.sku || row.charge_code) : ''}
                detail={
                  group.rows.length > 1
                    ? `${t('{count} options', { count: group.rows.length })}${group.axes.length ? ` · ${group.axes.map((a) => a.name).join(', ')}` : ''}`
                    : [text(row.brand), packLabel(row, details)].filter(Boolean).join(' · ')
                }
                price={group.rows.length > 1 ? fromPrice(group.rows) : row.unit_price}
                openPrice={row.open_price === true && group.rows.length === 1}
                stock={stock}
                unit={group.rows.length === 1 ? text(row.unit) : ''}
                disabled={
                  locked ||
                  (group.rows.length === 1 && unpriced) ||
                  stock.state === 'out' ||
                  stock.state === 'expired'
                }
                onAdd={browseOnly ? undefined : () => choose(group)}
              />
            );
          })}
          {!searching && current.kind === 'all' && baseRows.length >= limit && limit < LAST_PAGE && (
            <button type="button" className="pos-sale-more" onClick={() => setLimit(LAST_PAGE)}>
              <LayoutGrid size={30} aria-hidden="true" />
              <strong>{t('More products')}</strong>
              <span>{t('View more items')}</span>
            </button>
          )}
          {!searching && current.kind === 'all' && baseRows.length >= LAST_PAGE && (
            <p className="pos-sale-more" role="note">
              <Search size={17} aria-hidden="true" />
              <strong>{t('More products')}</strong>
              <span>{t('Search by name or SKU to find the rest')}</span>
            </p>
          )}
        </div>
        {searching && !loading && !tiles.length && searched.isSuccess && (
          <p className="pos-sale-muted">
            {browseOnly
              ? t('No matching items.')
              : t('No matching items. Press Enter to look the code up as a barcode.')}
          </p>
        )}
        {!browseOnly && searching && tiles.length > 0 && (
          <p className="pos-sale-muted pos-till-hint">
            {t('↑ ↓ choose a result, Enter adds it. Enter with none chosen looks the code up.')}
          </p>
        )}
        {!searching && current.kind === 'all' && base.isSuccess && !baseRows.length && (
          <p className="pos-sale-muted">{t('No items are priced on this register.')}</p>
        )}
        {!searching && current.kind === 'recent' && insights.isSuccess && !tiles.length && (
          <p className="pos-sale-muted">
            {t('Your recent items on this register appear here after your first sale.')}
          </p>
        )}
        {!searching && current.kind === 'frequent' && insights.isSuccess && !tiles.length && (
          <p className="pos-sale-muted">{t('No sales on this register in the last 30 days.')}</p>
        )}
        {!searching && current.kind === 'keys' && !tiles.length && (
          <p className="pos-sale-muted">{t('No matching quick keys.')}</p>
        )}
      </div>
      {children}
      {!browseOnly && picking && (
        <VariantPicker
          group={picking}
          details={details}
          locked={locked}
          onClose={() => setPicking(null)}
          onAdd={(row) => {
            onAdd(row);
            setPicking(null);
          }}
        />
      )}
    </section>
  );
}

function Chip({
  pressed,
  onClick,
  icon: Icon,
  children,
}: {
  pressed: boolean;
  onClick: () => void;
  icon: LucideIcon;
  children: ReactNode;
}) {
  return (
    <button type="button" aria-pressed={pressed} onClick={onClick} className="pos-sale-chip">
      <Icon size={17} aria-hidden="true" /> {children}
    </button>
  );
}

/** The lowest price of a family ("from Rs. 250.00"), or null when none is priced. */
function fromPrice(rows: Row[]): string | null {
  const prices = rows.map((r) => Number(r.unit_price)).filter((n) => Number.isFinite(n) && n >= 0);
  return prices.length ? String(Math.min(...prices)) : null;
}

/** A family is out only when every option is; low when any is. */
function familyStock(group: ProductGroup, details: Details): Stock {
  const all = group.rows.map((row) => stockOf(row, details));
  const sellable = all.some((s) => s.state === 'ok' || s.state === 'low' || s.state === 'unknown');
  if (!sellable)
    return {
      state: all.some((s) => s.state === 'expired') ? 'expired' : 'out',
      quantity: 0,
      sellable: 0,
      expired: 0,
    };
  return {
    state: all.some((s) => s.state === 'low')
      ? 'low'
      : all.every((s) => s.state === 'unknown')
        ? 'unknown'
        : 'ok',
    quantity: null,
    sellable: null,
    expired: 0,
  };
}

function ProductCard({
  id,
  active,
  option,
  name,
  photo,
  media,
  sku,
  detail,
  unit,
  price,
  openPrice,
  stock,
  disabled,
  onAdd,
}: {
  id: string;
  active: boolean;
  /** A search result (listbox option for the search field's arrow keys). */
  option: boolean;
  name: string;
  /** MB-6g: the product photo's thumbnail URL, '' for the initials badge. */
  photo: string;
  /** Some tile of the grid shows a photo: thumbnails take the photo's square. */
  media: boolean;
  sku: string;
  detail: string;
  unit: string;
  price: unknown;
  openPrice: boolean;
  stock: Stock;
  disabled: boolean;
  onAdd?: () => void;
}) {
  const { t } = useLocale();
  const label = stockText(stock, unit, t);
  const body = (
    <>
      <span className="pos-card-title">
        <ProductThumb name={name} src={photo} media={media} />
        <span className="pos-card-name">
          {onAdd && <span className="sr-only">{t('Add')} </span>}
          {name}
        </span>
      </span>
      <span className="pos-card-sku">
        {sku && t('SKU: {sku}', { sku })}
        {sku && (detail || unit) && ' · '}
        {detail || unit}
      </span>
      <span className="pos-card-price">
        {openPrice
          ? t('Open price')
          : price == null
            ? t('No price')
            : `${detail.includes('options') ? 'from ' : ''}${posMoney(price)}`}
      </span>
      <span className="pos-card-foot">
        {label && <span className={`pos-stock ${stockClass(stock)}`}>{label}</span>}
        {onAdd && (
          <span className="pos-card-add" aria-hidden="true">
            <Plus size={16} strokeWidth={2.6} />
          </span>
        )}
      </span>
    </>
  );
  if (!onAdd) return <article className="pos-card">{body}</article>;
  return (
    <button
      type="button"
      id={id}
      className={active ? 'pos-card pos-till-active' : 'pos-card'}
      role={option ? 'option' : undefined}
      aria-selected={option ? active : undefined}
      disabled={disabled}
      onClick={onAdd}
    >
      {body}
    </button>
  );
}

/** The CSS class of a stock state (`in` / `low` / `out`). */
export const stockClass = (stock: Stock) =>
  stock.state === 'ok' ? 'in' : stock.state === 'low' ? 'low' : stock.state === 'unknown' ? '' : 'out';

/**
 * The variant picker: one button per option of a product family (size, colour, flavour and pack), filtered by the
 * attribute chips, each with its price and live stock. Options that cannot be sold are disabled.
 */
export function VariantPicker({
  group,
  details,
  locked,
  onClose,
  onAdd,
}: {
  group: ProductGroup;
  details: Details;
  locked: boolean;
  onClose: () => void;
  onAdd: (row: Row) => void;
}) {
  const { t } = useLocale();
  const [chosen, setChosen] = useState<Record<string, string>>({});
  const options = pickVariant(group, chosen, details);
  return (
    <Overlay
      title={group.name}
      subtitle={t('Choose the option to add')}
      onClose={onClose}
      focusFirstField={false}
    >
      <div className="pos-till-picker">
        {group.axes.map((axis) => (
          <div key={axis.name} className="pos-till-axis" role="group" aria-label={axis.name}>
            <span>{axis.name}</span>
            {axis.values.map((value) => (
              <button
                type="button"
                key={value}
                className="pos-till-subcat"
                aria-pressed={chosen[axis.name] === value}
                onClick={() =>
                  setChosen((current) => {
                    const next = { ...current };
                    if (next[axis.name] === value) delete next[axis.name];
                    else next[axis.name] = value;
                    return next;
                  })
                }
              >
                {value}
              </button>
            ))}
          </div>
        ))}
        <ul className="pos-till-options">
          {options.map((row) => {
            const stock = stockOf(row, details);
            const variant = Object.values(variantOf(row, details)).join(' · ');
            const pack = packLabel(row, details);
            const label = stockText(stock, text(row.unit), t);
            return (
              <li key={rowKey(row)}>
                <button
                  type="button"
                  disabled={
                    locked ||
                    stock.state === 'out' ||
                    stock.state === 'expired' ||
                    (row.unit_price == null && row.open_price !== true)
                  }
                  onClick={() => onAdd(row)}
                >
                  <span>
                    <strong>{text(row.name)}</strong>
                    <small>{[variant, pack, text(row.sku)].filter(Boolean).join(' · ')}</small>
                  </span>
                  <span className="pos-till-option-end">
                    <strong>{row.open_price === true ? t('Open price') : posMoney(row.unit_price)}</strong>
                    {label && <small className={`pos-stock ${stockClass(stock)}`}>{label}</small>}
                  </span>
                </button>
              </li>
            );
          })}
          {!options.length && (
            <li className="pos-sale-muted">{t('No option matches. Clear a choice above.')}</li>
          )}
        </ul>
      </div>
    </Overlay>
  );
}
