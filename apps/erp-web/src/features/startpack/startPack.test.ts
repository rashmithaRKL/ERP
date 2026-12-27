import { describe, expect, it } from 'vitest';
import { routes } from '../../app/routes';
import type { Row, User } from '../../lib/api';
import { defaultSections, objectLink } from '../industry/industry';
import { warrantyRow } from '../pos/receipt';
import { prescriptionNotice } from '../pos/sale';
import { canNavigate } from '../subscription/modules';
import { cardLabel, changed, packSummary, showsCard, toggleIn } from './startPack';
import type { ShopProfileRow } from './startPack';

const owner: User = {
  id: 'owner',
  name: 'Shop Owner',
  email: 'owner@example.test',
  role: 'ADMIN',
  tenant: { id: 'shop' },
};

const bakeryOff: User = {
  ...owner,
  shop: {
    type: 'GROCERY',
    name: 'Grocery and mini-market',
    features: ['WASTE'],
    hiddenPages: ['/bake-plan', '/margins', '/branches', '/wholesale'],
    overviewCards: ['SALES_TODAY', 'LOW_STOCK'],
  },
};

const profile = (features: string[], cards: string[]): ShopProfileRow => ({
  type: 'BAKERY',
  package: 'bakery-shop',
  version: '1.0.0',
  name: 'Bakery and cake shop',
  application_id: 'a1',
  features,
  overview_cards: cards,
  receipt_header: 'Choice Of Collection',
  receipt_footer: 'Thank you',
  roles: [],
  applied_at: '2026-12-27T08:00:00Z',
  updated_at: '2026-12-27T08:00:00Z',
});

describe('shop start packs (V133)', () => {
  it('leaves the opt-in VAT codes out of the wizard until they are ticked', () => {
    const sections = [
      { section: 'UNITS', label: 'Units' },
      { section: 'TAXES', label: 'VAT codes', optIn: true },
      { section: 'ITEMS', label: 'Products' },
      { section: 'BOMS', label: 'BOMs' },
    ];
    expect(defaultSections(sections, { UNITS: 1, TAXES: 1, ITEMS: 22 })).toEqual(['UNITS', 'ITEMS']);
  });

  it('hides the pages the shop switched off and keeps every other route', () => {
    const route = (path: string) => routes.find((r) => r.path === path)!;
    expect(canNavigate(owner, route('/bake-plan'))).toBe(true);
    expect(canNavigate(bakeryOff, route('/bake-plan'))).toBe(false);
    expect(canNavigate(bakeryOff, route('/wholesale'))).toBe(false);
    expect(canNavigate(bakeryOff, route('/waste'))).toBe(true);
    expect(canNavigate(bakeryOff, route('/products'))).toBe(true);
  });

  it('shows every overview card until a shop type chooses them', () => {
    expect(showsCard(owner, 'CAKE_ORDERS')).toBe(true);
    expect(showsCard(bakeryOff, 'CAKE_ORDERS')).toBe(false);
    expect(showsCard(bakeryOff, 'LOW_STOCK')).toBe(true);
    expect(cardLabel('BANK_TRANSFERS')).toBe('Bank transfers to verify');
    expect(cardLabel('NEW_CARD')).toBe('NEW_CARD');
  });

  it('toggles a choice in catalogue order and knows when the profile changed', () => {
    const all = ['BAKE_PLAN', 'WASTE', 'BRANCHES', 'WHOLESALE'];
    expect(toggleIn(['WASTE'], 'BAKE_PLAN', all)).toEqual(['BAKE_PLAN', 'WASTE']);
    expect(toggleIn(['BAKE_PLAN', 'WASTE'], 'BAKE_PLAN', all)).toEqual(['WASTE']);
    const saved = profile(['WASTE', 'BAKE_PLAN'], ['SALES_TODAY']);
    expect(changed(saved, ['BAKE_PLAN', 'WASTE'], ['SALES_TODAY'])).toBe(false);
    expect(changed(saved, ['WASTE'], ['SALES_TODAY'])).toBe(true);
    expect(changed(saved, ['BAKE_PLAN', 'WASTE'], ['SALES_TODAY', 'LOW_STOCK'])).toBe(true);
    expect(changed(null, [], [])).toBe(false);
  });

  it('summarises a pack and links what it created', () => {
    expect(packSummary({ ITEMS: 22, CATEGORIES: 6, TILL: 1, EXPIRY_ALERTS: 2, UNITS: 1 })).toBe(
      '22 sample products, 6 categories, 1 unit, a till with its receipt, 2 expiry alerts',
    );
    expect(packSummary({ ITEMS: 1, EXPIRY_ALERTS: 1 })).toBe('1 sample product, 1 expiry alert');
    expect(objectLink('POS_PRICE')).toBe('/pos?tab=prices');
    expect(objectLink('POS_REGISTER')).toBe('/pos?tab=setup');
    expect(objectLink('SHOP_PROFILE')).toBe('/settings?tab=shop-type');
  });

  it('prints the warranty of a sold unit on the receipt', () => {
    expect(
      warrantyRow({
        warranty: { months: 12, type: 'MANUFACTURER', ends_on: '2027-12-27' },
      } as unknown as Row),
    ).toContain('Warranty 12 months (manufacturer) until 2027-12-27');
    expect(
      warrantyRow({ warranty: { months: 1, type: 'SELLER', ends_on: '2027-01-27' } } as unknown as Row),
    ).toContain('Warranty 1 month (seller)');
    expect(warrantyRow({ warranty: null })).toBe('');
    expect(warrantyRow({})).toBe('');
  });

  it('reminds the cashier once when a prescription medicine joins the cart', () => {
    const entry = {
      itemId: 'amox',
      chargeCode: null,
      unit: 'strip',
      description: 'Amoxicillin 250 mg capsules (sample)',
      sku: 'PKG-PH-AMOX-250',
      unitPrice: '120.00',
      openPrice: false,
      prescription: true,
    };
    expect(prescriptionNotice(entry, [])).toContain('prescription medicine');
    expect(prescriptionNotice(entry, [{ itemId: 'amox' }])).toBeNull();
    expect(prescriptionNotice({ ...entry, prescription: undefined }, [])).toBeNull();
  });
});
