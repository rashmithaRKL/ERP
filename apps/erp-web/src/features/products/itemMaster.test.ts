import { describe, expect, it } from 'vitest';
import {
  isStockedType,
  itemTypeHints,
  itemTypeLabels,
  itemTypePlural,
  itemTypes,
  neverPurchasedTypes,
  stockedItemTypes,
  unstockedItemTypes,
} from './itemMaster';

describe('V104 item types', () => {
  it('lists the manufacturing types first, then the retail types, each with a label, plural and hint', () => {
    expect(itemTypes.slice(0, 5)).toEqual([
      'RAW_MATERIAL',
      'SEMI_FINISHED',
      'FINISHED_GOOD',
      'PACKAGING',
      'SPARE_PART',
    ]);
    expect(itemTypes).toHaveLength(12);
    for (const type of itemTypes) {
      expect(itemTypeLabels[type]).toBeTruthy();
      expect(itemTypePlural[type]).toBeTruthy();
      expect(itemTypeHints[type]).toBeTruthy();
    }
  });

  it('keeps stock only for the stocked types, matching the API rules', () => {
    expect(stockedItemTypes).toEqual([
      'RAW_MATERIAL',
      'SEMI_FINISHED',
      'FINISHED_GOOD',
      'PACKAGING',
      'SPARE_PART',
      'TRADING_GOOD',
      'CONSUMABLE',
    ]);
    for (const type of unstockedItemTypes) expect(isStockedType(type)).toBe(false);
    expect(isStockedType('CONSUMABLE')).toBe(true);
    expect(neverPurchasedTypes).toEqual(['FINISHED_GOOD', 'KIT', 'MADE_TO_ORDER']);
  });
});
