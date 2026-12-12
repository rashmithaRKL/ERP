import { describe, expect, it } from 'vitest';
import type { State } from '../../lib/api';
import { buildAttention } from '../attention/attention';
import {
  applyBody,
  contentTotal,
  excludable,
  filterEntries,
  objectLink,
  previewPath,
  toggleExclude,
  totalsLine,
} from './industry';
import type { PreviewEntry } from './industry';

const BASE_STATE = {
  company: { id: 't' },
  factories: [],
  warehouses: [],
  partners: [],
  machines: [],
  items: [],
  orders: [],
  boms: [],
  bomLines: [],
  sales: [],
  purchases: [],
  lots: [],
  inspections: [],
  mrp: [],
  trend: [],
  metrics: { id: 'metrics', overdue: 0, pending_qc: 0 },
  sync: { id: 'sync' },
};

const entry = (section: string, code: string, status: PreviewEntry['status']): PreviewEntry => ({
  section,
  key: `${section}:${code}`,
  code,
  name: code,
  status,
});

describe('industry package helpers', () => {
  it('builds the preview query from sections, mapping overrides and exclusions', () => {
    expect(previewPath('plastics-packaging', '1.0.0', { sections: [], workCenters: {}, exclude: [] })).toBe(
      '/admin/industry-packages/plastics-packaging/versions/1.0.0/preview',
    );
    const path = previewPath('food-beverage', '1.1.0', {
      sections: ['ITEMS', 'BOMS'],
      workCenters: { MIXING: 'm-1', FILLING: 'NEW', PACKING: '' },
      exclude: ['ITEMS:PKG-FB-RM-SUGAR'],
    });
    const url = new URL(path, 'http://x');
    expect(url.pathname).toBe('/admin/industry-packages/food-beverage/versions/1.1.0/preview');
    expect(url.searchParams.get('sections')).toBe('ITEMS,BOMS');
    expect(url.searchParams.get('workCenters')).toBe('MIXING:m-1,FILLING:NEW');
    expect(url.searchParams.get('exclude')).toBe('ITEMS:PKG-FB-RM-SUGAR');
    expect(applyBody({ sections: ['ITEMS'], workCenters: { MIXING: 'NEW' }, exclude: [] })).toEqual({
      sections: ['ITEMS'],
      workCenters: { MIXING: 'NEW' },
      exclude: [],
    });
  });

  it('toggles exclusions and filters entries', () => {
    expect(toggleExclude([], 'ITEMS:A')).toEqual(['ITEMS:A']);
    expect(toggleExclude(['ITEMS:A', 'ITEMS:B'], 'ITEMS:A')).toEqual(['ITEMS:B']);
    const entries = [
      entry('ITEMS', 'A', 'CREATE'),
      entry('ITEMS', 'B', 'CONFLICT'),
      entry('BOMS', 'A@R01', 'UNAVAILABLE'),
    ];
    expect(filterEntries(entries, '', '')).toHaveLength(3);
    expect(filterEntries(entries, 'CONFLICT', '').map((e) => e.code)).toEqual(['B']);
    expect(filterEntries(entries, '', 'BOMS').map((e) => e.code)).toEqual(['A@R01']);
    expect(excludable('CREATE')).toBe(true);
    expect(excludable('EXCLUDED')).toBe(true);
    expect(excludable('EXISTS')).toBe(false);
    expect(excludable('NOT_ENTITLED')).toBe(false);
  });

  it('summarises totals in words and links created records to their pages', () => {
    expect(totalsLine({ CREATE: 12, EXISTS: 1, CONFLICT: 2, NOT_ENTITLED: 3 })).toBe(
      '12 to create · 1 already exists · 2 conflicts · 3 not in your plan',
    );
    expect(totalsLine({})).toBe('Nothing in the selected sections');
    expect(objectLink('BOM')).toBe('/boms');
    expect(objectLink('ROUTING')).toBe('/routings');
    expect(objectLink('INSPECTION_PLAN')).toBe('/quality?tab=plans');
    expect(objectLink('MAINTENANCE_PLAN')).toBe('/maintenance?tab=plans');
    expect(objectLink('APPROVAL_POLICY')).toBe('/settings?tab=policies');
    expect(contentTotal({ ITEMS: 14, BOMS: 4 })).toBe(18);
  });

  it('reminds planners of starter drafts still waiting for review', () => {
    const data = {
      ...BASE_STATE,
      industry_packages: {
        boms: 2,
        routings: 1,
        applications: 1,
        waiting_drafts: 3,
        drafts: [
          {
            kind: 'BOM',
            id: 'b1',
            label: 'PKG-PL-FG-JAR1L R01',
            package_name: 'Plastics and packaging',
            package_version: '1.0.0',
            applied_at: '2026-12-01T08:00:00Z',
          },
        ],
      },
    } as unknown as State;
    const attention = buildAttention({
      data,
      user: { id: 'p', role: 'PLANNER' },
      today: '2026-12-06',
      purchaseApprovers: [],
      canOpen: () => true,
    });
    const group = attention.groups.find((g) => g.key === 'starter-drafts');
    expect(group?.title).toBe('3 drafts created by a starter package are still waiting for review');
    expect(group?.path).toBe('/boms');
    expect(group?.items[0]).toMatchObject({ title: 'BOM PKG-PL-FG-JAR1L R01 is a draft', path: '/boms' });
    expect(group?.items[1].title).toBe('2 more drafts');
    // Without the state key (other roles) there is no group.
    const none = buildAttention({
      data: BASE_STATE as unknown as State,
      user: { id: 's', role: 'SALES' },
      today: '2026-12-06',
      purchaseApprovers: [],
      canOpen: () => true,
    });
    expect(none.groups.find((g) => g.key === 'starter-drafts')).toBeUndefined();
  });
});
