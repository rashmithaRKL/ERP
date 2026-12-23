import { describe, expect, it } from 'vitest';
import {
  columnLabel,
  duplicateTargets,
  initialMapping,
  isWorkbook,
  missingRequired,
  pasted,
  remember,
  remembered,
  toBase64,
} from './mapping';

const headers = [
  { source: 'Item Code', key: 'itemcode', suggested: 'sku', samples: ['0012'] },
  { source: 'Description', key: 'description', suggested: 'name', samples: ['Cake'] },
  { source: 'Retail', key: 'retail', suggested: 'selling_price', samples: ['450'] },
  { source: 'Notes', key: 'notes', suggested: '', samples: [] },
];
const columns = ['sku', 'name', 'selling_price', 'barcode', 'description'];

function memory() {
  const data = new Map<string, string>();
  return {
    getItem: (k: string) => data.get(k) ?? null,
    setItem: (k: string, v: string) => void data.set(k, v),
  };
}

describe('import column mapping', () => {
  it('starts from the server suggestions and leaves unknown columns ignored', () => {
    expect(initialMapping(headers, columns, {})).toEqual({
      'Item Code': 'sku',
      Description: 'name',
      Retail: 'selling_price',
      Notes: '',
    });
  });

  it('prefers what this browser chose before, ignores vanished columns and uses each column once', () => {
    const start = initialMapping(headers, columns, {
      itemcode: 'barcode',
      notes: 'removed_column',
      retail: 'barcode',
      description: 'description',
    });
    expect(start).toEqual({ 'Item Code': 'barcode', Description: 'description', Retail: '', Notes: '' });
    expect(missingRequired(start, ['sku', 'name'])).toEqual(['sku', 'name']);
  });

  it('remembers the mapping per import type and survives broken or blocked storage', () => {
    const store = memory();
    remember('products', { 'Item Code': 'sku', Notes: '' }, headers.slice(0, 1).concat(headers[3]), store);
    expect(remembered('products', store)).toEqual({ itemcode: 'sku', notes: '' });
    expect(remembered('items', store)).toEqual({});
    store.setItem('erp.imports.mapping.items', '{not json');
    expect(remembered('items', store)).toEqual({});
    const blocked = {
      getItem: () => {
        throw new Error('blocked');
      },
      setItem: () => {
        throw new Error('blocked');
      },
    };
    expect(remembered('products', blocked)).toEqual({});
    expect(() => remember('products', {}, headers, blocked)).not.toThrow();
  });

  it('finds columns chosen twice and labels columns for people', () => {
    expect(duplicateTargets({ a: 'sku', b: 'sku', c: '', d: '' })).toEqual(['sku']);
    expect(columnLabel('opening_quantity')).toBe('Opening quantity');
  });

  it('treats tab-separated pasted cells as PASTE and encodes workbooks as base64', () => {
    expect(pasted('sku\tname\n001\tCake').format).toBe('PASTE');
    expect(pasted('sku,name\n001,Cake').format).toBe('CSV');
    expect(isWorkbook('Stock.XLSX')).toBe(true);
    expect(isWorkbook('stock.csv')).toBe(false);
    expect(toBase64(new Uint8Array([80, 75, 3, 4]))).toBe('UEsDBA==');
  });
});
