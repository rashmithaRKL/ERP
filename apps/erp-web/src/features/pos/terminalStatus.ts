import { useCallback, useSyncExternalStore } from 'react';
import { useQuery } from '@tanstack/react-query';
import { useWorkspace } from '../../app/workspace';
import { request } from '../../lib/api';
import { text } from '../../lib/format';
import { POS, TILL_ROLES, lastRegister, qs, rememberRegister } from './api';
import type { Till } from './api';
import { useOnline } from './offline';

/**
 * The till state the POS terminal shell shows in its top bar (V90): which register (counter) is chosen, who is
 * selling, whether the device is online and whether the register needs a second person to approve overrides. The
 * register choice is shared with the till itself, so picking a counter in the top bar switches the till.
 */

// ------------------------------------------------------------------ register choice (shared by shell and till)

const listeners = new Set<() => void>();
const chosen = new Map<string, string>();
let locked = false;

function subscribe(listener: () => void) {
  listeners.add(listener);
  return () => listeners.delete(listener);
}
const emit = () => listeners.forEach((listener) => listener());

/**
 * The register the user works on, remembered per workspace and user, and a setter both the shell and till call. The
 * third value is true once the user picked a register on this page; until then the till may open on their own shift.
 */
export function useRegisterChoice() {
  const { user } = useWorkspace();
  const key = `${user.tenant.id}:${user.id}`;
  const registerId = useSyncExternalStore(
    subscribe,
    () => chosen.get(key) ?? lastRegister(user.tenant.id, user.id),
  );
  const explicit = useSyncExternalStore(subscribe, () => chosen.has(key));
  const select = useCallback(
    (id: string) => {
      if (locked) return;
      chosen.set(key, id);
      rememberRegister(user.tenant.id, user.id, id);
      emit();
    },
    [key, user.tenant.id, user.id],
  );
  return [registerId, select, explicit] as const;
}

/**
 * Which register the till opens on, given the default `GET /pos/till` answer: the one the user picked on this page;
 * otherwise the register of their own open shift; then the one they used last; else the server's default (null).
 * Only registers the user reaches count.
 */
export function tillRegister(available: Till, remembered: string, explicit: boolean): string | null {
  const reachable = (id: string | null | undefined) =>
    !!id && available.registers.some((register) => register.id === id);
  if (explicit && reachable(remembered)) return remembered;
  if (reachable(available.own_session_register_id)) return available.own_session_register_id ?? null;
  if (reachable(remembered)) return remembered;
  return null;
}

/**
 * The shift whose bank-transfer methods the till asks for: the open shift when it is the user's own or the user works
 * in the back office (a cashier may not read another cashier's shift), otherwise none.
 */
export function transferSession(till: Till, backOffice: boolean): string | null {
  const id = till.session?.id;
  if (id == null || id === '') return null;
  return till.session_is_mine === true || backOffice ? String(id) : null;
}

/** Set by the till while a sale is being paid or awaits confirmation: the register cannot be switched then. */
export function setRegisterLocked(value: boolean) {
  if (locked === value) return;
  locked = value;
  emit();
}

const useRegisterLocked = () => useSyncExternalStore(subscribe, () => locked);

/** `GET /pos/till` for the register {@link tillRegister} picks (the server's first one when it picks none). */
export function useTillQuery(registerId: string, enabled = true, explicit = false) {
  return useQuery({
    queryKey: [POS, 'till', registerId, explicit],
    enabled,
    queryFn: async ({ signal }) => {
      const options = { signal };
      const available = await request<Till>('/pos/till', undefined, undefined, options);
      const target = tillRegister(available, registerId, explicit);
      if (target && available.register?.id !== target)
        return request<Till>('/pos/till' + qs({ registerId: target }), undefined, undefined, options);
      return available;
    },
  });
}

// ------------------------------------------------------------------ the shell's view of the till

export type PosTerminalStatus = {
  /** The chosen register's name ('' while loading or when the user reaches none). */
  registerName: string;
  registerId: string;
  /** The registers the user may sell on (cashiers: those assigned to them). */
  registers: { id: string; name: string }[];
  /** Switches the till to another register (ignored while a payment is in progress, see `registerLocked`). */
  selectRegister: (id: string) => void;
  registerLocked: boolean;
  /** The cashier of the register's open session, else the signed-in user. */
  cashierName: string;
  /** V101: the open session's business date ('' without a session). */
  businessDate: string;
  /** V101: the open session belongs to an earlier business date and waits for a manager's recovery. */
  sessionStale: boolean;
  /** V101: a recovery count of this register waits for review; no shift opens until then. */
  recoveryPending: boolean;
  /** The browser's network state: sales are completed online only. */
  online: boolean;
  /**
   * The register's "second person" rule: when on, a supervisor other than the cashier must approve discounts above
   * the limit, price overrides and voids. Overrides always need a supervisor PIN; this is the stricter setting.
   */
  supervisorApproval: boolean;
  /** The register's discount limit before an approval is needed (null = none set). */
  maxDiscountPct: string | null;
  /** True when the register has an open session (`sessionMine` says whether it is the user's). */
  sessionOpen: boolean;
  sessionMine: boolean;
  /** The till read itself is loading. */
  loading: boolean;
};

/** Till state for the POS shell's top bar. Users without till access get an empty, idle status (no request). */
export function usePosTerminalStatus(): PosTerminalStatus {
  const { user, can } = useWorkspace();
  const sells = can(...TILL_ROLES);
  const [registerId, selectRegister, explicit] = useRegisterChoice();
  const registerLocked = useRegisterLocked();
  const online = useOnline();
  const till = useTillQuery(registerId, sells, explicit);
  const data = till.data;
  const register = data?.register ?? null;
  const session = data?.session ?? null;
  const max = register?.max_discount_pct;
  return {
    registerName: text(register?.name),
    registerId: text(register?.id),
    registers: (data?.registers ?? []).map((row) => ({ id: text(row.id), name: text(row.name) })),
    selectRegister,
    registerLocked,
    cashierName: text(session?.cashier) || user.name,
    businessDate: text(session?.business_date),
    sessionStale: data?.session_stale === true,
    recoveryPending: data?.register_recovery_pending === true,
    online,
    supervisorApproval: register?.second_person_override === true,
    maxDiscountPct: max == null || max === '' ? null : text(max),
    sessionOpen: session != null,
    sessionMine: session != null && data?.session_is_mine === true,
    loading: sells && till.isPending,
  };
}
