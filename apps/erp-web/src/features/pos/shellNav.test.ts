import { describe, expect, it } from 'vitest';
import { posViews } from './api';
import { activeNavKey, navChange, posNavItems, posPanel, posView } from './shellNav';

const as =
  (role: string) =>
  (...roles: string[]) =>
    role === 'ADMIN' || roles.includes(role);
const keys = (role: string) => posNavItems(posViews(as(role))).map((item) => item.key);

describe('POS workspace tabs per role', () => {
  it('gives a cashier the sale and history tabs', () => {
    expect(keys('CASHIER')).toEqual([
      'sale',
      'parked',
      'pickups',
      'reservations',
      'receipts',
      'return',
      'shift',
    ]);
  });

  it('adds the back-office views for sales managers and administrators', () => {
    const all = [
      'sale',
      'parked',
      'pickups',
      'reservations',
      'receipts',
      'return',
      'shift',
      'sessions',
      'pickup-monitor',
      'prices',
      'setup',
      'reports',
    ];
    expect(keys('SALES')).toEqual(all);
    expect(keys('ADMIN')).toEqual(['overview', ...all]);
  });

  it('gives finance receipts and the back office but nothing that needs the till', () => {
    expect(keys('FINANCE')).toEqual(['receipts', 'sessions', 'prices', 'setup', 'reports']);
  });

  it('gives other roles nothing', () => {
    expect(keys('WAREHOUSE')).toEqual([]);
  });
});

describe('POS workspace routing', () => {
  const items = posNavItems(posViews(as('SALES')));
  const item = (key: string) => items.find((entry) => entry.key === key)!;

  it('opens admin on the overview and keeps existing links to till panels and shift reviews', () => {
    const admin = posViews(as('ADMIN'));
    expect(posView(admin, null, null)).toBe('overview');
    expect(posView(admin, null, 'parked')).toBe('till');
    expect(posView(admin, 'till', null)).toBe('till');
    expect(posView(admin, 'sessions', 'parked')).toBe('sessions');
    expect(posView(posViews(as('CASHIER')), 'overview', null)).toBe('till');
  });

  it('opens cashier sections through ?panel= and back-office views through ?tab=', () => {
    expect(navChange(item('sale'), 'till')).toEqual({ tab: null, panel: null });
    expect(navChange(item('parked'), 'till')).toEqual({ tab: null, panel: 'parked' });
    expect(navChange(item('pickups'), 'till')).toEqual({ tab: null, panel: 'pickups' });
    expect(navChange(item('reservations'), 'till')).toEqual({ tab: null, panel: 'reservations' });
    expect(navChange(item('return'), 'till')).toEqual({ tab: null, panel: 'return' });
    expect(navChange(item('shift'), 'till')).toEqual({ tab: null, panel: 'shift' });
    expect(navChange(item('receipts'), 'till')).toEqual({ tab: 'receipts', panel: null });
    expect(navChange(item('sessions'), 'till')).toEqual({ tab: 'sessions', panel: null });
    expect(navChange(item('pickup-monitor'), 'till')).toEqual({ tab: 'pickup-monitor', panel: null });
  });

  it('drops the tab parameter for the role default view', () => {
    const finance = posNavItems(posViews(as('FINANCE')));
    expect(navChange(finance[0], 'receipts')).toEqual({ tab: null, panel: null });
  });

  it('highlights the open panel, else New sale on the till, else the tab', () => {
    expect(activeNavKey('till', null)).toBe('sale');
    expect(activeNavKey('till', 'return')).toBe('return');
    expect(activeNavKey('receipts', null)).toBe('receipts');
    expect(activeNavKey('reports', null)).toBe('reports');
  });

  it('accepts only known panels from the URL', () => {
    expect(posPanel('shift')).toBe('shift');
    expect(posPanel('reservations')).toBe('reservations');
    expect(posPanel('open')).toBeNull();
    expect(posPanel('')).toBeNull();
    expect(posPanel(null)).toBeNull();
  });
});
