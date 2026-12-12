import { useCallback, useSyncExternalStore } from 'react';
import { useQuery } from '@tanstack/react-query';
import { useWorkspace } from '../../app/workspace';
import { request } from '../../lib/api';
import { text } from '../../lib/format';
import { POS, lastRegister, qs, rememberRegister } from './api';
import type { Till } from './api';
import { useOnline } from './offline';

/**
 * Agent S's minimal stand-in for Agent T's `usePosTerminalStatus()` (V90): the same signature, built from the same
 * `GET /pos/till` query as the till (shared cache key), so the terminal top bar shows the register, cashier, connection
 * and supervisor-approval state. The lead keeps T's implementation when the two are merged.
 */
export type PosTerminalStatus = {
  registerName: string;
  registers: { id: string; name: string }[];
  selectRegister: (id: string) => void;
  cashierName: string;
  online: boolean;
  /** The register asks a second person (a POS manager) to approve overrides. */
  supervisorApproval: boolean;
  sessionOpen: boolean;
};

const listeners = new Set<() => void>();
const subscribe = (listener: () => void) => {
  listeners.add(listener);
  return () => listeners.delete(listener);
};

export function usePosTerminalStatus(): PosTerminalStatus {
  const { user } = useWorkspace();
  const online = useOnline();
  const registerId = useSyncExternalStore(subscribe, () => lastRegister(user.tenant.id, user.id));
  const till = useQuery({
    queryKey: [POS, 'till', registerId],
    queryFn: async ({ signal }) => {
      const options = { signal };
      const available = await request<Till>('/pos/till', undefined, undefined, options);
      if (
        registerId &&
        available.registers.some((register) => register.id === registerId) &&
        available.register?.id !== registerId
      )
        return request<Till>('/pos/till' + qs({ registerId }), undefined, undefined, options);
      return available;
    },
  });
  const selectRegister = useCallback(
    (id: string) => {
      rememberRegister(user.tenant.id, user.id, id);
      listeners.forEach((listener) => listener());
    },
    [user.tenant.id, user.id],
  );
  const data = till.data;
  return {
    registerName: text(data?.register?.name),
    registers: (data?.registers ?? []).map((register) => ({ id: register.id, name: text(register.name) })),
    selectRegister,
    cashierName: text(data?.session?.cashier) || user.name,
    online,
    supervisorApproval: data?.register?.second_person_override === true,
    sessionOpen: !!data?.session,
  };
}
