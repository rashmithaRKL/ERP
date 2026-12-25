import { describe, expect, it } from 'vitest';
import type { Row, State } from '../../lib/api';
import { buildAttention, ITEMS_PER_GROUP } from './attention';
import type { AttentionInput } from './attention';

const TODAY = '2026-11-26';

function state(overrides: Partial<State> = {}): State {
  return {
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
    maintenance: {
      open_breakdowns: 0,
      open_downtime: 0,
      overdue_plans: 0,
      awaiting_approval: 0,
      in_progress: 0,
      breakdowns: [],
      overdue: [],
    },
    qualityAlerts: {
      open_ncrs: 0,
      open_critical_ncrs: 0,
      overdue_capa_actions: 0,
      my_overdue_capa_actions: 0,
    },
    schedule: { published: null, late_orders: 0, unscheduled_orders: 0, late: [] },
    recalls: { open: 0, contained: 0, pending_customers: 0, active: [] },
    ...overrides,
  };
}

const input = (data: State, extra: Partial<AttentionInput> = {}): AttentionInput => ({
  data,
  user: { id: 'u-planner', role: 'PLANNER' },
  today: TODAY,
  purchaseApprovers: ['PLANNER'],
  canOpen: () => true,
  ...extra,
});

const rows = (n: number, make: (i: number) => Row) => Array.from({ length: n }, (_, i) => make(i));

describe('the shared attention model', () => {
  it('is caught up when nothing needs attention', () => {
    const a = buildAttention(input(state()));
    expect(a).toEqual({ groups: [], total: 0, caughtUp: true });
  });

  it('adds separate trial and seat notices only for workspace admins', () => {
    const data = state({
      subscription: {
        plan: { code: 'TRIAL', name: 'Trial' },
        modules: ['CORE'],
        seatLimit: 1,
        seatsUsed: 1,
        trialEndsOn: TODAY,
        trialDaysLeft: 0,
        readOnly: true,
        status: 'ACTIVE',
        attention: { trialEnding: true, seatsFull: true },
      },
    });
    const admin = buildAttention(input(data, { user: { id: 'admin', role: 'ADMIN' } }));
    expect(admin.total).toBe(2);
    expect(admin.groups.map(({ key, tone, path }) => ({ key, tone, path }))).toEqual([
      { key: 'subscription-trial', tone: 'red', path: '/settings?tab=subscription' },
      { key: 'subscription-seats', tone: 'amber', path: '/settings?tab=subscription' },
    ]);
    expect(buildAttention(input(data)).caughtUp).toBe(true);
  });

  it('tells workspace admins about every provider change to an administrator login (M5)', () => {
    const data = state({
      subscription: {
        plan: { code: 'STANDARD', name: 'Standard' },
        modules: ['CORE'],
        seatLimit: null,
        seatsUsed: 2,
        trialEndsOn: null,
        trialDaysLeft: null,
        readOnly: false,
        status: 'ACTIVE',
        attention: { trialEnding: false, seatsFull: false, providerActions: 2 },
        providerActions: [
          {
            id: 'a2',
            action: 'WORKSPACE_ADMIN_PASSWORD_RESET',
            account: 'owner@client.test',
            detail: 'Asked by phone',
            by: 'Dex Operator (service provider)',
            at: '2026-12-21T10:00:00Z',
          },
          {
            id: 'a1',
            action: 'WORKSPACE_ADMIN_ADDED',
            account: 'second@client.test',
            detail: '',
            by: 'Dex Operator (service provider)',
            at: '2026-12-20T10:00:00Z',
          },
        ],
      },
    });
    const admin = buildAttention(input(data, { user: { id: 'admin', role: 'ADMIN' } }));
    expect(admin.total).toBe(2);
    const group = admin.groups.find((g) => g.key === 'provider-admin-logins');
    expect(group).toMatchObject({ tone: 'amber', count: 2, path: '/settings?tab=audit' });
    expect(group?.items.map((i) => i.title)).toEqual([
      'Administrator password reset: owner@client.test',
      'Administrator added: second@client.test',
    ]);
    expect(group?.items[0].body).toContain('Dex Operator (service provider)');
    expect(group?.items[0].body).toContain('Asked by phone');
    expect(buildAttention(input(data)).caughtUp).toBe(true);
  });

  it('counts every record once and lists the same records the overview summarizes', () => {
    const data = state({
      maintenance: {
        open_breakdowns: 7,
        open_downtime: 8,
        overdue_plans: 1,
        awaiting_approval: 0,
        in_progress: 0,
        breakdowns: rows(5, (i) => ({ id: `d${i}`, number: `DT-${i}`, machine: `M${i}`, work_order: null })),
        overdue: [
          { id: 'p1', number: 'PM-1', title: 'Lubrication', machine: 'IM-01', next_due_date: '2026-11-20' },
        ],
      },
      qualityAlerts: { open_ncrs: 4, open_critical_ncrs: 3, overdue_capa_actions: 0 },
      recalls: {
        open: 1,
        contained: 1,
        pending_customers: 2,
        active: [
          {
            id: 'r1',
            number: 'RCL-1',
            status: 'OPEN',
            severity: 'CRITICAL',
            title: 'Resin',
            pending_customers: 0,
          },
          {
            id: 'r2',
            number: 'RCL-2',
            status: 'CONTAINED',
            severity: 'MAJOR',
            title: 'Caps',
            pending_customers: 2,
          },
        ],
      },
      mrp: [
        { id: 'm1', name: 'HDPE resin · RM-001', shortage: 12.5, uom: 'kg' },
        { id: 'm2', name: 'Caps', shortage: 0, uom: 'pcs' },
      ],
      orders: [
        { id: 'o1', number: 'MO-1', status: 'IN_PROGRESS', due_date: '2026-11-25', product: 'Bottle' },
        { id: 'o2', number: 'MO-2', status: 'COMPLETED', due_date: '2026-11-01', product: 'Bottle' },
        { id: 'o3', number: 'MO-3', status: 'APPROVED', due_date: TODAY, product: 'Preform' },
      ],
      metrics: { id: 'metrics', overdue: 1, pending_qc: 2 },
      inspections: [
        { id: 'i1', status: 'PENDING', item: 'Resin', lot: 'L-1' },
        { id: 'i2', status: 'PENDING', item: 'Bottle', lot: 'L-2' },
        { id: 'i3', status: 'PASSED', item: 'Caps', lot: 'L-3' },
      ],
    });
    const a = buildAttention(input(data));
    const byKey = Object.fromEntries(a.groups.map((g) => [g.key, g]));
    expect(a.groups.map((g) => g.key)).toEqual([
      'recalls-open',
      'breakdowns',
      'orders-overdue',
      'ncrs-critical',
      'shortages',
      'recall-customers',
      'plans-overdue',
      'inspections',
    ]);
    expect(a.groups.map((g) => g.tone)).toEqual([
      'red',
      'red',
      'red',
      'red',
      'amber',
      'amber',
      'amber',
      'blue',
    ]);
    // 1 recall + 7 breakdowns + 1 overdue order + 3 critical NCRs + 1 shortage + 2 customers + 1 plan + 2 inspections
    expect(a.total).toBe(18);
    expect(a.caughtUp).toBe(false);
    // Five breakdown rows plus "2 more" (the state key lists at most five).
    expect(byKey.breakdowns.items).toHaveLength(ITEMS_PER_GROUP + 1);
    expect(byKey.breakdowns.items.at(-1)).toMatchObject({
      title: '2 more open breakdowns',
      path: '/maintenance?tab=downtime',
    });
    expect(byKey.breakdowns.title).toBe('7 machines are down with breakdowns');
    // A summary row stands for all critical NCRs: no "more" row.
    expect(byKey['ncrs-critical'].items).toHaveLength(1);
    // One row per contained recall, covering its customers; a single recall links straight to its drawer.
    expect(byKey['recall-customers'].items).toEqual([
      expect.objectContaining({
        title: 'Recall RCL-2: 2 customers to notify',
        path: '/traceability?tab=recalls&recall=r2',
      }),
    ]);
    expect(byKey['recalls-open'].path).toBe('/traceability?tab=recalls&recall=r1');
    expect(byKey.shortages.title).toBe('HDPE resin is running low');
    expect(byKey['orders-overdue'].items.map((i) => i.title)).toEqual(['MO-1 is overdue']);
    expect(byKey.inspections.count).toBe(2);
    expect(byKey['plans-overdue'].path).toBe('/maintenance?tab=plans');
  });

  it('only shows groups whose page the role can open', () => {
    const data = state({
      mrp: [{ id: 'm1', name: 'Resin', shortage: 3, uom: 'kg' }],
      maintenance: {
        open_breakdowns: 1,
        open_downtime: 1,
        overdue_plans: 0,
        awaiting_approval: 0,
        in_progress: 0,
        breakdowns: [{ id: 'd1', number: 'DT-1', machine: 'BM-01' }],
        overdue: [],
      },
      metrics: { id: 'metrics', overdue: 0, pending_qc: 1 },
      inspections: [{ id: 'i1', status: 'PENDING', item: 'Resin', lot: 'L-1' }],
    });
    const sales = buildAttention(
      input(data, {
        user: { id: 'u-sales', role: 'SALES' },
        canOpen: (path) => !['/planning', '/maintenance', '/purchasing'].includes(path),
      }),
    );
    expect(sales.groups.map((g) => g.key)).toEqual(['inspections']);
    expect(sales.total).toBe(1);
  });

  it('asks approvers to approve other people’s purchase orders and flags late deliveries', () => {
    const data = state({
      purchases: [
        {
          id: 'po1',
          number: 'PO-1',
          status: 'SUBMITTED',
          created_by: 'u-wh',
          submitted_by: 'u-wh',
          supplier: 'Lanka Polymer',
        },
        {
          id: 'po2',
          number: 'PO-2',
          status: 'SUBMITTED',
          created_by: 'u-planner',
          submitted_by: 'u-planner',
        },
        { id: 'po3', number: 'PO-3', status: 'APPROVED', due_date: '2026-11-20', supplier: 'Ceylon Caps' },
        { id: 'po4', number: 'PO-4', status: 'PARTIAL', due_date: '2026-12-20', supplier: 'Ceylon Caps' },
      ],
    });
    const planner = buildAttention(input(data));
    expect(planner.groups.map((g) => [g.key, g.count])).toEqual([
      ['purchase-approvals', 1],
      ['deliveries-late', 1],
    ]);
    const warehouse = buildAttention(input(data, { user: { id: 'u-wh', role: 'WAREHOUSE' } }));
    expect(warehouse.groups.map((g) => g.key)).toEqual(['deliveries-late']);
  });

  it('tells planners when the published schedule may be out of date', () => {
    const data = state({
      schedule: {
        published: { id: 'run1', number: 'SCH-3' },
        late_orders: 2,
        unscheduled_orders: 0,
        late: [
          {
            id: 'x',
            order_id: 'o1',
            number: 'MO-9',
            product: 'Bottle',
            due_date: TODAY,
            lateness_minutes: 150,
          },
        ],
        changes_since_publish: 4,
      },
    });
    const planner = buildAttention(input(data));
    expect(planner.groups.map((g) => g.key)).toEqual(['schedule-late', 'schedule-stale']);
    expect(planner.total).toBe(3);
    expect(planner.groups[0].items[0].body).toBe('Bottle · due 2026-11-26 · projected late by 3 h');
    expect(planner.groups[0].items.at(-1)?.title).toBe('1 more late order');
    expect(planner.groups[1].items[0].body).toBe('4 changes since SCH-3 was run');
    const operator = buildAttention(input(data, { user: { id: 'u-op', role: 'OPERATOR' } }));
    expect(operator.groups.map((g) => g.key)).toEqual(['schedule-late']);
  });

  it('shows the licence notice like the header banner: read-only for everyone, expiry warnings for admins', () => {
    const licence = {
      state: 'VALID' as const,
      readOnly: false,
      enforced: true,
      endsAt: '2026-12-10T00:00:00Z',
      graceEndsAt: '2026-12-24T00:00:00Z',
      daysLeft: 14,
      graceDaysLeft: 0,
      evaluationEndsAt: null,
      evaluationDaysLeft: 0,
      expiringSoon: true,
      revoked: false,
      message: 'The licence expires in 14 days.',
    };
    const soon = state({ licence });
    expect(buildAttention(input(soon)).caughtUp).toBe(true);
    const admin = buildAttention(input(soon, { user: { id: 'u-admin', role: 'ADMIN' } }));
    expect(admin.groups.map((g) => [g.key, g.tone, g.path])).toEqual([
      ['licence', 'amber', '/settings?tab=licence'],
    ]);
    expect(admin.total).toBe(1);
    const readOnly = state({
      licence: { ...licence, state: 'EXPIRED', readOnly: true, message: 'Your data is safe.' },
    });
    const planner = buildAttention(input(readOnly));
    expect(planner.groups[0]).toMatchObject({ key: 'licence', tone: 'red', path: '/settings', count: 1 });
    expect(planner.groups[0].items).toEqual([
      { key: 'licence:notice', title: 'Read-only workspace', body: 'Your data is safe.', path: '/settings' },
    ]);
  });

  describe('V35 backups', () => {
    const NOW = new Date('2026-12-03T06:00:00Z');
    const healthy = {
      configured: true,
      demo: false,
      last_success_at: '2026-12-02T20:00:42Z',
      last_attempt_at: '2026-12-02T20:00:42Z',
      last_result: 'SUCCESS',
      last_message: null,
      last_drill_at: '2026-11-20T04:45:00Z',
      last_drill_result: 'PASSED',
      last_passed_drill_at: '2026-11-20T04:45:00Z',
      next_backup_at: '2026-12-03T20:00:00Z',
      backup_overdue: false,
      drill_overdue: false,
      last_failed: false,
      max_age_hours: 48,
      drill_max_age_days: 90,
    };
    const admin = { id: 'u-admin', role: 'ADMIN' };

    it('needs no attention while the backup and the drill are recent', () => {
      expect(buildAttention(input(state({ backups: healthy }), { user: admin, now: NOW })).caughtUp).toBe(
        true,
      );
    });

    it('raises a red item when no backup succeeded in 48 hours and an amber one for an old drill', () => {
      const data = state({
        backups: {
          ...healthy,
          backup_overdue: true,
          drill_overdue: true,
          last_success_at: '2026-11-30T20:00:00Z',
          last_passed_drill_at: '2026-08-20T04:45:00Z',
        },
      });
      const a = buildAttention(input(data, { user: admin, now: NOW }));
      expect(a.groups.map((g) => [g.key, g.tone, g.path, g.count])).toEqual([
        ['backups-missing', 'red', '/settings?tab=backups', 1],
        ['restore-drill', 'amber', '/settings?tab=backups', 1],
      ]);
      expect(a.groups[0].title).toBe('No successful backup in the last 48 hours');
      expect(a.groups[0].body).toBe('The last successful backup was 2 days ago.');
      expect(a.groups[1].title).toBe('Restore drill older than 90 days');
      expect(a.total).toBe(2);
    });

    it('flags a failed latest attempt even while the last success is recent', () => {
      const data = state({
        backups: {
          ...healthy,
          last_failed: true,
          last_message: 'disk full',
          last_attempt_at: '2026-12-03T05:00:00Z',
        },
      });
      const a = buildAttention(input(data, { user: admin, now: NOW }));
      expect(a.groups.map((g) => [g.key, g.tone])).toEqual([['backups-failed', 'amber']]);
      expect(a.groups[0].items[0].body).toContain('disk full');
    });

    it('shows nothing to roles that never receive the state key', () => {
      // The server sends `backups` to administrators only; without it no group appears for anyone.
      expect(buildAttention(input(state(), { now: NOW })).caughtUp).toBe(true);
      expect(buildAttention(input(state(), { user: admin, now: NOW })).caughtUp).toBe(true);
    });
  });
});

describe('year-end attention (V79)', () => {
  const finance = { id: 'u-fin', role: 'FINANCE' };
  const yearEnd = {
    start_month: 4,
    overdue: [{ key: 2024, label: '2024/25', start: '2024-04-01', end: '2025-03-31', days: 605 }],
    awaiting_approval: 1,
    awaiting_my_approval: 1,
    awaiting: [
      {
        key: 2025,
        label: '2025/26',
        number: 'YE-2025-26',
        prepared_at: '2026-11-20T10:00:00Z',
        prepared_by_name: 'Sanduni',
      },
    ],
  };

  it('flags overdue fiscal years and closing journals awaiting the viewer, linking to the year', () => {
    const a = buildAttention(input(state({ year_end: yearEnd }), { user: finance }));
    const overdue = a.groups.find((g) => g.key === 'year-end-overdue');
    expect(overdue?.count).toBe(1);
    expect(overdue?.items[0].title).toBe('Fiscal year 2024/25 ended 605 days ago and is not closed');
    expect(overdue?.path).toBe('/accounting?tab=year-end&year=2024');
    const approval = a.groups.find((g) => g.key === 'year-end-approval');
    expect(approval?.title).toBe('1 closing journal awaits your approval');
    expect(approval?.items[0].title).toBe('Closing journal awaiting your approval');
    expect(approval?.items[0].path).toBe('/accounting?tab=year-end&year=2025');
  });

  it('shows nothing when no year is overdue and nothing awaits the viewer', () => {
    const quiet = { ...yearEnd, overdue: [], awaiting_my_approval: 0, awaiting: [] };
    expect(buildAttention(input(state({ year_end: quiet }), { user: finance })).caughtUp).toBe(true);
    expect(
      buildAttention(input(state({ year_end: yearEnd }), { user: finance, canOpen: () => false })).caughtUp,
    ).toBe(true);
  });
});

describe('V125 recipe margins', () => {
  it('raises one group for the baked products below their target margin, linking to the margins', () => {
    const bakery = {
      tomorrow: {
        date: TODAY,
        calendar: null,
        status: 'SUGGESTED' as const,
        products: 3,
        units: 90,
        ingredients_short: 0,
      },
      below_margin: 2,
      alerts: [
        {
          id: 'a1',
          name: 'Fish bun',
          margin_pct: 18.4,
          threshold_pct: 25,
          cause: 'Supplier price: Mackerel',
        },
        { id: 'a2', name: 'Egg roll', margin_pct: 21, threshold_pct: 25, cause: 'Supplier price: Eggs' },
      ],
    };
    const group = buildAttention(input(state({ bakery }))).groups.find(
      (g) => g.key === 'margins-below-target',
    );
    expect(group?.count).toBe(2);
    expect(group?.path).toBe('/margins');
    expect(group?.title).toBe('2 baked products are below their target margin');
    expect(group?.items.map((i) => [i.title, i.body])).toEqual([
      ['Fish bun: 18.4 % against 25 %', 'Supplier price: Mackerel'],
      ['Egg roll: 21 % against 25 %', 'Supplier price: Eggs'],
    ]);
    expect(
      buildAttention(input(state({ bakery: { ...bakery, below_margin: 0, alerts: [] } }))).groups.some(
        (g) => g.key === 'margins-below-target',
      ),
    ).toBe(false);
    expect(
      buildAttention(input(state({ bakery }), { canOpen: (path) => path !== '/margins' })).groups.some(
        (g) => g.key === 'margins-below-target',
      ),
    ).toBe(false);
  });
});

describe('V128 waste and expiry attention', () => {
  const waste = (patch: Partial<NonNullable<State['waste']>> = {}): NonNullable<State['waste']> => ({
    shop_warehouse_id: 'w-shop',
    leftovers: { date: TODAY, lots: 3, overdue: 0, due: true, units: 18, value: 540, recorded: false },
    expiring: {
      lots: 2,
      value: 4200,
      week_lots: 2,
      week_value: 4200,
      expired_lots: 0,
      expired_value: 0,
      top: [
        {
          lot_id: 'l1',
          lot_number: 'RCV-1',
          item_id: 'cream',
          name: 'Fresh cream',
          uom: 'l',
          warehouse_name: 'Raw store',
          expiry_date: '2026-11-27',
          days_left: 1,
          quantity: 1,
          value: 2200,
        },
      ],
    },
    waste_week: { quantity: 12, value: 480 },
    markdown_hints: 2,
    alerts_open: 2,
    ...patch,
  });
  const keys = (attention: ReturnType<typeof buildAttention>) => attention.groups.map((g) => g.key);

  it('asks the shop to record the leftovers at close and to consider markdowns', () => {
    const shop = buildAttention(input(state({ waste: waste() }), { user: { id: 'u', role: 'SALES' } }));
    const leftovers = shop.groups.find((g) => g.key === 'waste-leftovers');
    expect(leftovers?.title).toBe('3 lots left over to record');
    expect(leftovers?.path).toBe('/waste?tab=leftovers');
    expect(keys(shop)).toContain('waste-markdown-hints');
    const expiring = shop.groups.find((g) => g.key === 'waste-expiring');
    expect(expiring?.title).toBe('Rs. 4,200 of stock expires this week');
    expect(expiring?.items[0].title).toBe('Fresh cream: 1 l');
    expect(expiring?.items[0].body).toContain('expires in 1 day');
  });

  it('waits for closing unless a day was missed', () => {
    const morning = waste({ leftovers: { ...waste().leftovers, due: false } });
    expect(
      keys(buildAttention(input(state({ waste: morning }), { user: { id: 'u', role: 'SALES' } }))),
    ).not.toContain('waste-leftovers');
    const missed = waste({ leftovers: { ...waste().leftovers, due: false, overdue: 1 } });
    const group = buildAttention(
      input(state({ waste: missed }), { user: { id: 'u', role: 'SALES' } }),
    ).groups.find((g) => g.key === 'waste-leftovers');
    expect(group?.tone).toBe('red');
  });

  it('shows planners and finance only the expiring stock, and nothing without the waste page', () => {
    expect(keys(buildAttention(input(state({ waste: waste() }))))).toEqual(['waste-expiring']);
    expect(
      keys(buildAttention(input(state({ waste: waste() }), { canOpen: (path) => path !== '/waste' }))),
    ).toEqual([]);
    expect(keys(buildAttention(input(state({ waste: null }))))).toEqual([]);
  });
});
