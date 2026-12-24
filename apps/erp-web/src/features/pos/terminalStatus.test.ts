import { describe, expect, it } from 'vitest';
import type { Till } from './api';
import { tillRegister, transferSession } from './terminalStatus';

function till(over: Partial<Till> = {}): Till {
  return {
    registers: [
      { id: 'cake', code: 'CAKE', name: 'Cake counter' },
      { id: 'front', code: 'FRONT', name: 'Front counter' },
    ],
    denominations: [],
    pin_set: false,
    register: { id: 'cake', code: 'CAKE', name: 'Cake counter' },
    session: null,
    methods: [],
    quick_keys: [],
    parked: [],
    ...over,
  };
}

describe('the register the till opens on', () => {
  it("prefers the user's own open shift over the server's first register and the last one used", () => {
    expect(tillRegister(till({ own_session_register_id: 'front' }), '', false)).toBe('front');
    expect(tillRegister(till({ own_session_register_id: 'front' }), 'cake', false)).toBe('front');
  });

  it('then the register used last, then the server default', () => {
    expect(tillRegister(till(), 'front', false)).toBe('front');
    expect(tillRegister(till(), '', false)).toBeNull();
    expect(tillRegister(till(), 'gone', false)).toBeNull();
  });

  it('keeps a register the user picked on this page, even away from their own shift', () => {
    expect(tillRegister(till({ own_session_register_id: 'front' }), 'cake', true)).toBe('cake');
  });

  it('ignores an own shift on a register the user no longer reaches', () => {
    expect(tillRegister(till({ own_session_register_id: 'elsewhere' }), '', false)).toBeNull();
  });
});

describe('the shift the till asks for bank-transfer methods', () => {
  const owners = till({ session: { id: 'owner-shift' }, session_is_mine: false });

  it("skips another cashier's shift for a cashier (it would answer 404)", () => {
    expect(transferSession(owners, false)).toBeNull();
  });

  it('asks for the own shift, and for any shift from the back office', () => {
    expect(transferSession(till({ session: { id: 'mine' }, session_is_mine: true }), false)).toBe('mine');
    expect(transferSession(owners, true)).toBe('owner-shift');
  });

  it('asks for none without an open shift', () => {
    expect(transferSession(till(), true)).toBeNull();
  });
});
