import { createContext, useContext, useEffect, useState } from 'react';
import type { ReactNode } from 'react';
import { useLocation } from 'react-router-dom';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import type { UseQueryResult } from '@tanstack/react-query';
import { request } from '../lib/api';
import type { Row, State, User } from '../lib/api';
import { readScoped, writeScoped } from '../lib/browserStorage';
import { num } from '../lib/format';
import { isActive } from '../lib/rows';
import { TRIAL_READ_ONLY_HINT } from '../features/subscription/subscription';
import type { Field, FormSpec } from '../components';

/** The stored favorite paths; anything that is not a list of strings (an older or damaged value) is ignored. */
export function parseFavorites(raw: string | null): string[] {
  try {
    const value: unknown = JSON.parse(raw || '[]');
    return Array.isArray(value) ? value.filter((path): path is string => typeof path === 'string') : [];
  } catch {
    return [];
  }
}

/** Cross-page figures derived from the `/api/state` payload (shell badges, overview, planning, quality…). */
export type WorkspaceSummary = {
  /** Manufacturing orders that are not closed, cancelled or completed. */
  active: Row[];
  /** MRP lines with a net shortage. */
  shortages: Row[];
  /** Inspections awaiting a decision. */
  pendingQc: Row[];
  /** Good output in the reporting period (pieces). */
  output: number;
  /** Scrap in the reporting period (pieces). */
  scrap: number;
  /** Good output / (good + scrap), in percent. */
  yieldPct: number;
};

/** The list sections every page may read from `/api/state`. */
const LIST_SECTIONS = [
  'factories',
  'warehouses',
  'partners',
  'machines',
  'items',
  'orders',
  'boms',
  'bomLines',
  'sales',
  'purchases',
  'lots',
  'inspections',
  'mrp',
  'trend',
] as const;

/**
 * V84: the API leaves out the sections a role may not read (a till-only CASHIER receives the company, sync and licence
 * only). Missing list sections become empty lists and missing figures empty records, so the shell and shared widgets
 * (search, export, summary) never read an absent section.
 */
export function withStateDefaults(state: Partial<State>): State {
  const out: Record<string, unknown> = { ...state };
  for (const key of LIST_SECTIONS) if (!Array.isArray(out[key])) out[key] = [];
  for (const key of ['company', 'metrics', 'sync'] as const) if (!out[key]) out[key] = { id: key };
  return out as State;
}

export function summarize(
  data: Partial<Pick<State, 'orders' | 'mrp' | 'inspections' | 'metrics'>> | undefined,
): WorkspaceSummary {
  const active = data?.orders?.filter(isActive) ?? [];
  const shortages = data?.mrp?.filter((m) => num(m.shortage) > 0) ?? [];
  const pendingQc = data?.inspections?.filter((i) => i.status === 'PENDING') ?? [];
  const output = num(data?.metrics?.output);
  const scrap = num(data?.metrics?.scrap);
  const yieldPct = output + scrap ? (output / (output + scrap)) * 100 : 0;
  return { active, shortages, pendingQc, output, scrap, yieldPct };
}

export type Workspace = {
  /** The signed-in user (pages only render after login). */
  user: User;
  /** The shared `/api/state?days=` payload. Pages are only rendered once it has loaded; see `useStateData()`. */
  data: State | undefined;
  stateQuery: UseQueryResult<State, Error>;
  summary: WorkspaceSummary;
  /** Reporting period in days (header period selector). Part of the tenant-scoped `['state', …]` query key. */
  days: number;
  setDays: (days: number) => void;
  /** True when the user's role is in `roles` (no implicit ADMIN). Used for navigation visibility. */
  allowed: (roles: string[]) => boolean;
  /** True for ADMIN or any of `roles`. `can()` means "admin only". */
  can: (...roles: string[]) => boolean;
  /** A `mutate()` call is in flight. Disable action buttons while true. */
  busy: boolean;
  /**
   * POST `body` to `url`, then refresh workspace data and show a toast. Errors are shown as a toast
   * (and inside the order drawer). Ignored while another `mutate()` is in flight.
   */
  mutate: (url: string, body?: unknown) => Promise<void>;
  /** Invalidate the `['state']` and `['order']` queries and the paged `manufacturing`, `quality` and `reports` lists. */
  refresh: () => Promise<void>;
  /** Show a toast. Messages containing "success" or "downloaded" use the success style. */
  notify: (message: string) => void;
  /** Open the shared transaction form dialog. On success it refreshes data and shows a toast. */
  openForm: (spec: FormSpec) => void;
  /** `openForm` shortcut that POSTs the form values to `url` with the dialog's idempotency key. */
  postForm: (title: string, url: string, fields: Field[], description?: string, submit?: string) => void;
  /** Open the manufacturing order drawer. */
  openOrder: (id: string) => void;
  /** Open the BOM revision editor dialog. */
  openBomEditor: () => void;
  /** Workspace-level text filter for `filterRows()`. Reset whenever the route changes. */
  search: string;
  setSearch: (value: string) => void;
  /** Favorite page paths (kept in browser storage for this account and workspace until sign-out). */
  favorites: string[];
  toggleFavorite: (path: string) => void;

  // Overlay state rendered by the shell (app/App.tsx). Pages should use the helpers above instead.
  toast: string;
  setToast: (message: string) => void;
  form: FormSpec | undefined;
  closeForm: () => void;
  orderId: string | undefined;
  closeOrder: () => void;
  /** Last `mutate()` error, shown in the order drawer. Cleared when the drawer target changes. */
  actionError: string;
  bomEditor: boolean;
  closeBomEditor: () => void;
};

/**
 * Owns the tenant-wide state for WorkspaceShell. Pages read it through `useWorkspace()`.
 */
export function useWorkspaceState(user: User): Omit<Workspace, 'user'> {
  const qc = useQueryClient();
  const path = useLocation().pathname;
  const [actionError, setActionError] = useState('');
  const [bomEditor, setBomEditor] = useState(false);
  const [days, setDays] = useState(14);
  const [form, setForm] = useState<FormSpec>();
  const [detail, setDetail] = useState<string>();
  const [toast, setToast] = useState('');
  const [busy, setBusy] = useState(false);
  const [search, setSearch] = useState('');
  const owner = { tenantId: user.tenant.id, userId: user.id };
  const [favorites, setFavorites] = useState<string[]>(() => parseFavorites(readScoped('favorites', owner)));
  const stateQuery = useQuery({
    queryKey: [
      'state',
      days,
      user.tenant.id,
      user.id,
      user.entitlements?.modules,
      user.entitlements?.readOnly,
    ],
    queryFn: async () => withStateDefaults(await request<Partial<State>>(`/state?days=${days}`)),
  });
  const data = stateQuery.data;
  useEffect(() => {
    setActionError('');
  }, [detail]);
  useEffect(() => {
    setSearch('');
  }, [path]);
  useEffect(() => {
    if (!toast) return;
    const timeout = setTimeout(() => setToast(''), 6500);
    return () => clearTimeout(timeout);
  }, [toast]);
  const allowed = (roles: string[]) => roles.includes(user.role);
  const can = (...roles: string[]) => allowed(['ADMIN', ...roles]);
  const notify = (message: string) => setToast(message);
  async function refresh() {
    await Promise.all([
      qc.invalidateQueries({ queryKey: ['state'] }),
      qc.invalidateQueries({ queryKey: ['lookup'] }),
      qc.invalidateQueries({ queryKey: ['order'] }),
      // Server-paged lists (V9) that every transaction can change.
      qc.invalidateQueries({ queryKey: ['manufacturing'] }),
      qc.invalidateQueries({ queryKey: ['quality'] }),
      qc.invalidateQueries({ queryKey: ['reports'] }),
    ]);
  }
  async function mutate(url: string, body: unknown = {}) {
    if (busy) return;
    setBusy(true);
    setActionError('');
    try {
      if (user.publicDemo) throw new Error('The public demo uses read-only sample data.');
      if (user.entitlements?.readOnly) throw new Error(TRIAL_READ_ONLY_HINT);
      await request(url, body);
      await refresh();
      notify('Transaction posted successfully.');
    } catch (e) {
      setActionError((e as Error).message);
      notify((e as Error).message);
    } finally {
      setBusy(false);
    }
  }
  function openForm(spec: FormSpec) {
    setForm(spec);
  }
  const postForm = (title: string, url: string, fields: Field[], description?: string, submit?: string) =>
    openForm({ title, description, fields, submit, run: (v, k) => request(url, v, k) });
  function toggleFavorite(page: string) {
    const next = favorites.includes(page) ? favorites.filter((x) => x !== page) : [...favorites, page];
    setFavorites(next);
    writeScoped('favorites', owner, JSON.stringify(next));
  }
  return {
    data,
    stateQuery,
    summary: summarize(data),
    days,
    setDays,
    allowed,
    can,
    busy,
    mutate,
    refresh,
    notify,
    openForm,
    postForm,
    openOrder: (id) => setDetail(id),
    openBomEditor: () => setBomEditor(true),
    search,
    setSearch,
    favorites,
    toggleFavorite,
    toast,
    setToast,
    form,
    closeForm: () => setForm(undefined),
    orderId: detail,
    closeOrder: () => setDetail(undefined),
    actionError,
    bomEditor,
    closeBomEditor: () => setBomEditor(false),
  };
}

const WorkspaceContext = createContext<Workspace | null>(null);

export function WorkspaceProvider({ value, children }: { value: Workspace; children: ReactNode }) {
  return <WorkspaceContext.Provider value={value}>{children}</WorkspaceContext.Provider>;
}

/** Shared session, data and action helpers for pages and features. */
export function useWorkspace(): Workspace {
  const workspace = useContext(WorkspaceContext);
  if (!workspace) throw new Error('useWorkspace() must be used inside the signed-in workspace shell.');
  return workspace;
}

/**
 * The workspace when rendered inside WorkspaceShell, otherwise null: components shared with the V37 scoped inventory
 * (which has no company-wide workspace or `/api/state`) read it instead of `useWorkspace()`.
 */
export function useOptionalWorkspace(): Workspace | null {
  return useContext(WorkspaceContext);
}

/** The loaded `/api/state` payload. Route pages are only rendered once it is available. */
export function useStateData(): State {
  const { data } = useWorkspace();
  if (!data) throw new Error('useStateData() was called before workspace data loaded.');
  return data;
}
