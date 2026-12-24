import { useEffect, useRef } from 'react';
import { keepPreviousData, useQuery, useQueryClient } from '@tanstack/react-query';
import { useWorkspace } from '../../app/workspace';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';

/**
 * Item type codes in display order (V4 adds `SEMI_FINISHED`; V11 `SPARE_PART`: maintenance stock, never a BOM
 * component; V104 the retail types from `TRADING_GOOD`).
 */
export const itemTypes = [
  'RAW_MATERIAL',
  'SEMI_FINISHED',
  'FINISHED_GOOD',
  'PACKAGING',
  'SPARE_PART',
  'TRADING_GOOD',
  'CONSUMABLE',
  'SERVICE',
  'NON_STOCK',
  'DIGITAL',
  'KIT',
  'MADE_TO_ORDER',
] as const;
export type ItemType = (typeof itemTypes)[number];

/**
 * V104: types without lots, stock movements or counts. Services, non-stock and digital items post revenue and tax
 * only; a kit issues its components; a made-to-order item sells through a cake (pickup) order.
 */
export const unstockedItemTypes: readonly string[] = [
  'SERVICE',
  'NON_STOCK',
  'DIGITAL',
  'KIT',
  'MADE_TO_ORDER',
];
/** Types that keep stock (counts, lots, BOM materials, kit components). */
export const stockedItemTypes = itemTypes.filter((t) => !unstockedItemTypes.includes(t));
/** V104: made or assembled here, never bought in (the purchasable flag stays off). */
export const neverPurchasedTypes: readonly string[] = ['FINISHED_GOOD', 'KIT', 'MADE_TO_ORDER'];
export const isStockedType = (type: unknown) => !unstockedItemTypes.includes(String(type));

export const itemTypeLabels: Record<string, string> = {
  RAW_MATERIAL: 'Raw material',
  SEMI_FINISHED: 'Semi-finished',
  FINISHED_GOOD: 'Finished good',
  PACKAGING: 'Packaging',
  SPARE_PART: 'Spare part',
  TRADING_GOOD: 'Trading good',
  CONSUMABLE: 'Consumable',
  SERVICE: 'Service',
  NON_STOCK: 'Non-stock',
  DIGITAL: 'Digital',
  KIT: 'Kit or hamper',
  MADE_TO_ORDER: 'Made to order',
};
export const itemTypePlural: Record<string, string> = {
  RAW_MATERIAL: 'Raw materials',
  SEMI_FINISHED: 'Semi-finished',
  FINISHED_GOOD: 'Finished goods',
  PACKAGING: 'Packaging',
  SPARE_PART: 'Spare parts',
  TRADING_GOOD: 'Trading goods',
  CONSUMABLE: 'Consumables',
  SERVICE: 'Services',
  NON_STOCK: 'Non-stock',
  DIGITAL: 'Digital',
  KIT: 'Kits',
  MADE_TO_ORDER: 'Made to order',
};
/** One line per type for the type picker: what the type does with stock and at the till. */
export const itemTypeHints: Record<string, string> = {
  RAW_MATERIAL: 'Bought and consumed in production; stocked.',
  SEMI_FINISHED: 'Made here and used in another product; stocked.',
  FINISHED_GOOD: 'Made here and sold; stocked, never purchased.',
  PACKAGING: 'Packing material; stocked.',
  SPARE_PART: 'Maintenance stock; never a BOM component.',
  TRADING_GOOD: 'Bought in and resold as it is (cake tools, party items); stocked.',
  CONSUMABLE: 'Bought and sold or used by weight, volume or count (ingredients); stocked.',
  SERVICE: 'Work you charge for (cake decoration); no stock, revenue and tax only.',
  NON_STOCK: 'A charge or item you never count (delivery); no stock, revenue and tax only.',
  DIGITAL: 'Codes, vouchers or downloads; no stock, revenue and tax only.',
  KIT: 'A bundle or hamper of stocked items; selling it issues the components.',
  MADE_TO_ORDER: 'Made for one customer (custom cakes); booked as a cake order, no finished stock.',
};

/** V104 storage conditions of an item. */
export const storageConditions = ['AMBIENT', 'CHILLED', 'FROZEN'] as const;
export const storageLabels: Record<string, string> = {
  AMBIENT: 'Ambient',
  CHILLED: 'Chilled',
  FROZEN: 'Frozen',
};

export const unitKinds = ['COUNT', 'MASS', 'VOLUME', 'LENGTH', 'AREA', 'PACKAGE'] as const;

/** `GET /api/items` */
export type ItemPage = {
  items: Row[];
  total: number;
  next: string;
  facets: Record<string, number>;
  /** V104: the workspace's brands with their item counts. */
  brands?: { brand: string; items: number }[];
};
export type ItemFilters = {
  q: string;
  type: string;
  category: string;
  active: string;
  brand: string;
  /** `none` = products without a barcode (labels to generate), `any` = with one. */
  barcode?: string;
};

export type UnitChoice = {
  code: string;
  name: string;
  kind: string;
  decimals: number;
  factor: number | string;
  source: 'BASE' | 'ITEM' | 'STANDARD';
  purchase: boolean;
  sales: boolean;
};
export type Attribute = { name: string; values: string[] };
export type VariantRow = Row & { values?: Record<string, string> };
export type Family = {
  templateId: string;
  code: string;
  name: string;
  attributes: Attribute[];
  items: VariantRow[];
};

/** `GET /api/items/{id}` */
export type ItemDetail = {
  item: Row;
  usage: {
    movements: boolean;
    referenced: boolean;
    skuLocked: boolean;
    unitLocked: boolean;
    typeLocked: boolean;
    /** V104: why the type cannot change now (stock, documents, open orders, kit components), or null. */
    typeLockReason?: string | null;
  };
  categoryPath: Row[];
  units: UnitChoice[];
  conversions: Row[];
  barcodes: Row[];
  scaleLabel?: { prefix: string; unit_code: string; decimal_places: number } | null;
  variants: Family | null;
  stock: { warehouses: Row[]; lots: Row[] };
  whereUsed: Row[];
  producedBy: Row[];
  movements: Row[];
  activity: Row[];
  /** V104: the kit's components (component base units per kit) with their available stock. */
  kit?: Row[];
  /** V104: whole kits the components' available stock makes (kits only). */
  kitAvailable?: number | string | null;
  /** V104: the kits this item is a component of. */
  kitOf?: Row[];
};

/** `GET /api/item-templates/{id}` */
export type FamilyDetail = { template: Row & { attributes: Attribute[] }; variants: VariantRow[] };
export type FamilyRow = Row & { attributes: Attribute[] };

export function readItemBarcode(code: string) {
  return request<{
    barcode: string;
    unit: string;
    baseQuantity: number | null;
    baseUnit: string;
    item: Row;
    quantity?: number;
    barcodeType?: 'SCALE_WEIGHT';
  }>(`/items/by-barcode?code=${encodeURIComponent(code)}`);
}

export const itemKeys = {
  all: ['items'] as const,
  page: (filters: ItemFilters, cursor: string) => ['items', 'page', filters, cursor] as const,
  detail: (id: string) => ['items', 'detail', id] as const,
  movements: (id: string, cursor: string) => ['items', 'movements', id, cursor] as const,
  units: (id: string) => ['items', 'units', id] as const,
};

const query = (params: Record<string, string>) => {
  const search = new URLSearchParams(Object.entries(params).filter(([, v]) => v !== ''));
  const text = search.toString();
  return text ? `?${text}` : '';
};

export function useItemPage(filters: ItemFilters, cursor: string, limit = 25) {
  return useQuery({
    queryKey: itemKeys.page(filters, cursor),
    queryFn: () => request<ItemPage>(`/items${query({ ...filters, after: cursor, limit: String(limit) })}`),
    placeholderData: keepPreviousData,
  });
}

export function useItemDetail(id: string | undefined) {
  return useQuery({
    queryKey: itemKeys.detail(id || ''),
    queryFn: () => request<ItemDetail>(`/items/${id}`),
    enabled: !!id,
  });
}

export function useItemMovements(id: string, cursor: string) {
  return useQuery({
    queryKey: itemKeys.movements(id, cursor),
    queryFn: () =>
      request<{ items: Row[]; next: string }>(`/items/${id}/movements${query({ before: cursor })}`),
    placeholderData: keepPreviousData,
  });
}

export function useUnits() {
  return useQuery({ queryKey: ['units'], queryFn: () => request<{ items: Row[] }>('/units') });
}

export function useCategories() {
  return useQuery({
    queryKey: ['item-categories'],
    queryFn: () => request<{ items: Row[] }>('/item-categories'),
  });
}

export function useFamilies() {
  return useQuery({
    queryKey: ['item-templates'],
    queryFn: () => request<{ items: FamilyRow[] }>('/item-templates'),
  });
}

export function useFamily(id: string | undefined) {
  return useQuery({
    queryKey: ['item-templates', id],
    queryFn: () => request<FamilyDetail>(`/item-templates/${id}`),
    enabled: !!id,
  });
}

/**
 * Re-fetches the item master queries whenever the shared workspace data is refreshed (every successful form,
 * `mutate()` or `refresh()` call refreshes `['state']`), so dialogs opened from anywhere keep this page current.
 */
export function useItemMasterSync() {
  const qc = useQueryClient();
  const { stateQuery } = useWorkspace();
  const updated = stateQuery.dataUpdatedAt;
  const first = useRef(updated);
  useEffect(() => {
    if (updated === first.current) return;
    first.current = updated;
    for (const key of [['items'], ['units'], ['item-categories'], ['item-templates']])
      void qc.invalidateQueries({ queryKey: key });
  }, [qc, updated]);
}

/** Drops empty optional form values so the API receives `null` instead of an empty string. */
export const compact = (values: Record<string, string>) =>
  Object.fromEntries(Object.entries(values).filter(([, v]) => v !== ''));

/** Parses `Size: 500ml, 1L` lines into family attributes. */
export function parseAttributes(textValue: string): Attribute[] {
  return textValue
    .split('\n')
    .map((line) => line.trim())
    .filter(Boolean)
    .map((line) => {
      const [name, ...rest] = line.split(':');
      return {
        name: name.trim(),
        values: rest
          .join(':')
          .split(',')
          .map((v) => v.trim())
          .filter(Boolean),
      };
    });
}

export const formatAttributes = (attributes: Attribute[]) =>
  attributes.map((a) => `${a.name}: ${a.values.join(', ')}`).join('\n');
