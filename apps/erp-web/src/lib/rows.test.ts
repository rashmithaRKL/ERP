import { describe, expect, it } from 'vitest';
import { shows } from './rows';

describe('shows', () => {
  it('is true when the server sent the field on any row', () => {
    expect(shows([{ id: '1', unit_cost: 12 }], 'unit_cost')).toBe(true);
    expect(shows([{ id: '1' }, { id: '2', unit_cost: null }], 'unit_cost')).toBe(true);
    expect(shows({ id: '1', value_amount: 0 }, 'value_amount')).toBe(true);
  });

  it('is false when the field was left out for the role', () => {
    expect(shows([{ id: '1', quantity: 5 }], 'unit_cost')).toBe(false);
    expect(shows({ id: '1' }, 'value_amount')).toBe(false);
    expect(shows(undefined, 'value_amount')).toBe(true);
  });

  it('hides nothing for an empty list', () => {
    expect(shows([], 'unit_cost')).toBe(true);
  });
});
