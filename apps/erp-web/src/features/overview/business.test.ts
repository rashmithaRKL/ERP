import { describe, expect, it } from 'vitest';
import { findRoute, routeFor, sampleDataKey, workspaceCaptionKey } from '../../app/routes';
import type { Row, SubscriptionEntitlements, User } from '../../lib/api';
import { makesProducts } from '../branding/brand';
import { businessLinks, cakesDue, lowStock, salesTotals } from './business';

const FACTORY = ['INVENTORY', 'WAREHOUSE', 'MANUFACTURING', 'SALES_PROCUREMENT', 'FINANCE', 'POS'];
const BAKERY = ['INVENTORY', 'FINANCE', 'POS'];

function user(modules: string[], role = 'ADMIN'): User {
  return {
    id: 'u1',
    name: 'Dilini',
    email: 'owner@bakery.test',
    role,
    tenant: { id: 't1', name: 'Sample Bakery', currency: 'LKR', demo: true },
    branding: { accentColor: null, logo: null },
    theme: {},
    entitlements: { modules: ['CORE', ...modules] } as SubscriptionEntitlements,
  } as User;
}

describe('the overview of a manufacturing workspace', () => {
  it('stays the factory overview, with the manufacturing export and sample manufacturing data', () => {
    const factory = user(FACTORY);
    const overview = routeFor(findRoute('/'), factory);
    expect(makesProducts(factory)).toBe(true);
    expect(overview).toMatchObject({
      heading: 'Factory overview',
      eyebrow: 'YOUR FACTORY, IN FOCUS',
      description: 'Everything you need to keep production moving.',
    });
    expect(overview?.exportRows).toBeUndefined();
    expect(overview?.action?.label).toBe('New manufacturing order');
    expect(sampleDataKey(factory)).toBe('shell.viewingSampleData');
    expect(workspaceCaptionKey(factory)).toBe('shell.manufacturingWorkspace');
  });
});

describe('the overview of a shop or bakery workspace (no Manufacturing)', () => {
  const bakery = user(BAKERY);

  it('is the business overview, without the orders export or factory wording', () => {
    const overview = routeFor(findRoute('/'), bakery);
    expect(makesProducts(bakery)).toBe(false);
    expect(overview).toMatchObject({
      heading: 'Business overview',
      eyebrow: 'YOUR BUSINESS, IN FOCUS',
    });
    expect(JSON.stringify([overview?.heading, overview?.eyebrow, overview?.description])).not.toMatch(
      /factory|production|manufactur/i,
    );
    expect(overview?.exportRows).toBeNull();
    expect(sampleDataKey(bakery)).toBe('shell.viewingSampleBusinessData');
    // Other pages keep their own wording.
    expect(routeFor(findRoute('/pos'), bakery)).toBe(findRoute('/pos'));
  });

  it("links to the pages the user may open: the owner all four, the accountant's own, the cashier the till", () => {
    expect(businessLinks(bakery).map((link) => link.label)).toEqual([
      'Point of sale',
      'Products & materials',
      'Inventory',
      'Accounting',
    ]);
    expect(businessLinks(user(BAKERY, 'FINANCE')).map((link) => link.path)).toEqual([
      '/pos',
      '/inventory',
      '/accounting',
    ]);
    expect(businessLinks(user(BAKERY, 'CASHIER')).map((link) => link.path)).toEqual(['/pos']);
    expect(businessLinks(user(['FINANCE'])).map((link) => link.path)).not.toContain('/pos');
  });

  it("sums today's till takings across registers", () => {
    expect(
      salesTotals([
        { id: 'a', net_sales: '4200.00', receipts: 3 },
        { id: 'b', net_sales: '1850.50', receipts: 2 },
      ]),
    ).toEqual({ net: 6050.5, receipts: 5 });
    expect(salesTotals(undefined)).toEqual({ net: 0, receipts: 0 });
  });

  it('lists stocked products at or below safety stock, emptiest first', () => {
    const items: Row[] = [
      { id: '1', name: 'Fish bun', type: 'FINISHED_GOOD', available: 3, reorder_level: 5 },
      { id: '2', name: 'Cake box', type: 'TRADING_GOOD', available: 0, reorder_level: 10 },
      { id: '3', name: 'Croissant', type: 'FINISHED_GOOD', available: 30, reorder_level: 5 },
      { id: '4', name: 'Delivery', type: 'NON_STOCK', available: 0, reorder_level: 1 },
      { id: '5', name: 'Old loaf', type: 'FINISHED_GOOD', available: 0, reorder_level: 5, active: false },
    ];
    expect(lowStock(items).map((item) => item.name)).toEqual(['Cake box', 'Fish bun']);
  });

  it('counts cake orders due today and tomorrow from the calendar', () => {
    const day = (date: string, cakes: number, ready: number) => ({
      date,
      cakes,
      ready,
      reservations: 0,
      production: 0,
      awaiting_production: 0,
      in_production: 0,
      collected: 0,
      expiring: 0,
      balance_due: 0,
    });
    expect(cakesDue([day('2026-12-24', 1, 0), day('2026-12-25', 2, 1)], '2026-12-24', '2026-12-25')).toEqual({
      today: 1,
      tomorrow: 2,
      ready: 1,
    });
  });
});
