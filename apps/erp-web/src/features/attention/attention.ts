import {
  ArchiveRestore,
  BookOpenCheck,
  Calculator,
  CalendarClock,
  DatabaseBackup,
  ClipboardCheck,
  FileText,
  Hourglass,
  HandCoins,
  KeyRound,
  Landmark,
  Percent,
  ListChecks,
  Mail,
  Network,
  Package,
  Scale,
  ScanBarcode,
  ShieldAlert,
  ShoppingCart,
  Tag,
  Timer,
  Trash2,
  Unlock,
  Truck,
  UsersRound,
  Wrench,
} from 'lucide-react';
import type { LucideIcon } from 'lucide-react';
import type { Row, State } from '../../lib/api';
import { date, fmt, num, text } from '../../lib/format';
import { isActive } from '../../lib/rows';
import { auditLabel } from '../audit/auditLabel';
import { backupAttention } from '../backups/backupStatus';
import { licenceBanner } from '../licensing/licence';
import { seatsLabel, trialEndedMessage } from '../subscription/subscription';
import { shopServerGroups } from './shopServerAttention';

/**
 * The single attention model (V16). The Overview "Needs your attention" panel, the attention center and the header bell
 * all read {@link buildAttention}, so their counts, items, links and the "all caught up" state always agree.
 *
 * A **group** is one kind of exception (open breakdowns, late scheduled orders, …) with the number of records behind it
 * (`count`, tenant-wide where the state key provides a count) and up to {@link ITEMS_PER_GROUP} detail items for the
 * attention center; when a group has more records than items, a final "more" item links to the page. The total is the
 * sum of the group counts. A group only appears when the user's role can open the page it links to.
 */

export type AttentionTone = 'red' | 'amber' | 'blue';

export type AttentionItem = { key: string; title: string; body: string; path: string };

export type AttentionGroup = {
  key: string;
  tone: AttentionTone;
  icon: LucideIcon;
  /** Records behind the group (e.g. open breakdowns), never less than the detail items. */
  count: number;
  /** One-line summary for the overview card. */
  title: string;
  body: string;
  /** Link text and target of the overview card. */
  action: string;
  path: string;
  /** Detail rows for the attention center (at most ITEMS_PER_GROUP, plus a "more" row). */
  items: AttentionItem[];
};

export type Attention = { groups: AttentionGroup[]; total: number; caughtUp: boolean };

export type AttentionInput = {
  data: State;
  user: { id: string; role: string };
  /** Business date (Asia/Colombo, `yyyy-mm-dd`). */
  today: string;
  /** Roles that may approve purchase orders under the tenant's policy (ADMIN implied). */
  purchaseApprovers: string[];
  /** Whether the user's role sees the page behind `path` in its navigation. */
  canOpen: (path: string) => boolean;
  /** Current time for "N hours ago" texts (V35 backups); defaults to now. */
  now?: Date;
};

/** Detail items per group in the attention center. */
export const ITEMS_PER_GROUP = 5;

const plural = (count: number, one: string, many: string) => `${fmt(count)} ${count === 1 ? one : many}`;
const day = (value: unknown) => text(value).substring(0, 10);
const hoursLate = (minutes: unknown) => {
  const h = Math.round(num(minutes) / 60);
  return h >= 48 ? `${fmt(Math.round(h / 24))} days` : `${fmt(Math.max(h, 1))} h`;
};

/** A detail row and the number of records it stands for (1 by default; a summary row covers the whole group). */
type Draft = AttentionItem & { covers?: number };

/** Detail items, cut to ITEMS_PER_GROUP, plus "N more" when the group counts more records than the items cover. */
function itemsOf(
  key: string,
  count: number,
  rows: Draft[],
  path: string,
  more: [string, string],
): AttentionItem[] {
  const shown = rows.slice(0, ITEMS_PER_GROUP);
  const covered = shown.reduce((sum, r) => sum + (r.covers ?? 1), 0);
  const items = shown.map(({ key: k, title, body, path: p }) => ({ key: k, title, body, path: p }));
  return count > covered
    ? [
        ...items,
        {
          key: `${key}:more`,
          title: plural(count - covered, `more ${more[0]}`, `more ${more[1]}`),
          body: '',
          path,
        },
      ]
    : items;
}

export function buildAttention({
  data,
  user,
  today,
  purchaseApprovers,
  canOpen,
  now = new Date(),
}: AttentionInput): Attention {
  const groups: AttentionGroup[] = [];
  const add = (group: Omit<AttentionGroup, 'items'> & { rows: Draft[]; more: [string, string] }) => {
    const { rows, more, ...rest } = group;
    const count = Math.max(group.count, 0);
    if (!count || !canOpen(rest.path.split('?')[0])) return;
    groups.push({ ...rest, count, items: itemsOf(rest.key, count, rows, rest.path, more) });
  };
  const isApprover = user.role === 'ADMIN' || purchaseApprovers.includes(user.role);

  // ---- V36 licence: read-only and grace for everyone; expiry, evaluation and clock warnings for administrators (the
  // same notice as the header banner, from `licenceBanner`).
  const licence = licenceBanner(data.licence, user.role);
  if (licence) {
    const path = licence.manage ? '/settings?tab=licence' : '/settings';
    add({
      key: 'licence',
      tone: licence.tone,
      icon: KeyRound,
      count: 1,
      title: licence.title,
      body: licence.message,
      action: licence.manage ? 'Manage licence' : 'Open administration',
      path,
      rows: [{ key: 'licence:notice', title: licence.title, body: licence.message, path }],
      more: ['', ''],
    });
  }

  const subscription = user.role === 'ADMIN' ? data.subscription : undefined;
  if (subscription) {
    const path = '/settings?tab=subscription';
    const addSubscription = (key: string, tone: AttentionTone, title: string, body: string) =>
      add({
        key,
        tone,
        icon: CalendarClock,
        count: 1,
        title,
        body,
        action: 'View subscription',
        path,
        rows: [{ key: `${key}:notice`, title, body, path }],
        more: ['', ''],
      });
    if (subscription.attention.trialEnding) {
      const days = subscription.trialDaysLeft ?? 0;
      addSubscription(
        'subscription-trial',
        subscription.readOnly ? 'red' : 'amber',
        subscription.readOnly ? 'Workspace trial ended' : 'Workspace trial ends soon',
        subscription.readOnly
          ? trialEndedMessage(subscription.trialEndsOn)
          : `Your trial ends in ${days} ${days === 1 ? 'day' : 'days'}.`,
      );
    }
    if (subscription.attention.seatsFull)
      addSubscription(
        'subscription-seats',
        'amber',
        'Workspace seat limit reached',
        seatsLabel(subscription.seatsUsed, subscription.seatLimit),
      );
    // MB-0i security review (M5): every change the service provider made to an administrator login in the last 7
    // days, so an activation link the provider issued is never used unnoticed.
    const provider = subscription.providerActions ?? [];
    if (provider.length) {
      const auditPath = '/settings?tab=audit';
      add({
        key: 'provider-admin-logins',
        tone: 'amber',
        icon: ShieldAlert,
        count: provider.length,
        title: 'Your service provider changed administrator logins',
        body: `${plural(provider.length, 'change', 'changes')} in the last 7 days. Check each one was expected.`,
        action: 'Open the audit trail',
        path: auditPath,
        rows: provider.map((p) => ({
          key: `provider:${p.id}`,
          title: `${auditLabel(p.action)}: ${p.account}`,
          body: `${p.by}, ${date(p.at)}${p.detail ? ` · ${p.detail}` : ''}`,
          path: auditPath,
        })),
        more: ['change', 'changes'],
      });
    }
  }

  // ---- V35 backups (administrators only: the `backups` state key is sent to ADMIN only). A missing backup endangers
  // every record, so it leads the red items; a failed latest attempt and an old restore drill are amber.
  const backupPath = '/settings?tab=backups';
  const backups = backupAttention(data.backups, now);
  const backupGroup = (
    key: string,
    tone: AttentionTone,
    icon: LucideIcon,
    notice: { title: string; body: string },
  ) =>
    add({
      key,
      tone,
      icon,
      count: 1,
      title: notice.title,
      body: notice.body,
      action: 'Open backups',
      path: backupPath,
      rows: [{ key: `${key}:notice`, title: notice.title, body: notice.body, path: backupPath }],
      more: ['', ''],
    });
  if (backups.missing) backupGroup('backups-missing', 'red', DatabaseBackup, backups.missing);
  if (backups.failed) backupGroup('backups-failed', 'amber', DatabaseBackup, backups.failed);
  if (backups.drill) backupGroup('restore-drill', 'amber', ArchiveRestore, backups.drill);

  // ---- red: things that stop or endanger delivery
  const recalls = data.recalls;
  const openRecalls = (recalls?.active ?? []).filter((r) => r.status === 'OPEN');
  add({
    key: 'recalls-open',
    tone: 'red',
    icon: Network,
    count: num(recalls?.open),
    title: plural(num(recalls?.open), 'recall is not contained yet', 'recalls are not contained yet'),
    body: 'Put the affected stock on hold before it moves on.',
    action: 'Open recalls',
    path:
      num(recalls?.open) === 1 && openRecalls.length === 1
        ? `/traceability?tab=recalls&recall=${encodeURIComponent(openRecalls[0].id)}`
        : '/traceability?tab=recalls',
    rows: openRecalls.map((r) => ({
      key: `recall:${r.id}`,
      title: `Recall ${text(r.number)} is not contained yet`,
      body: `${text(r.severity).toLowerCase()} · ${text(r.title)}`,
      path: `/traceability?tab=recalls&recall=${encodeURIComponent(r.id)}`,
    })),
    more: ['open recall', 'open recalls'],
  });

  const maintenance = data.maintenance;
  add({
    key: 'breakdowns',
    tone: 'red',
    icon: Wrench,
    count: num(maintenance?.open_breakdowns),
    title: plural(
      num(maintenance?.open_breakdowns),
      'machine is down with a breakdown',
      'machines are down with breakdowns',
    ),
    body: 'Approve and start the repair to get production running again.',
    action: 'Open downtime',
    path: '/maintenance?tab=downtime',
    rows: (maintenance?.breakdowns ?? []).map((b) => ({
      key: `breakdown:${b.id}`,
      title: `${text(b.machine)} is down (breakdown)`,
      body: b.work_order
        ? `${text(b.number)} · repair ${text(b.work_order)}`
        : `${text(b.number)} · no repair requested yet`,
      path: '/maintenance?tab=downtime',
    })),
    more: ['open breakdown', 'open breakdowns'],
  });

  const schedule = data.schedule;
  const firstLate = schedule?.late?.[0];
  add({
    key: 'schedule-late',
    tone: 'red',
    icon: CalendarClock,
    count: num(schedule?.late_orders),
    title: plural(num(schedule?.late_orders), 'order will finish late', 'orders will finish late'),
    body: firstLate
      ? `${text(firstLate.number)} (${text(firstLate.product)}) is projected past its due date in the published schedule.`
      : 'The published schedule projects them past their due dates.',
    action: 'Open production schedule',
    path: '/schedule',
    rows: (schedule?.late ?? []).map((o) => ({
      key: `late:${text(o.order_id) || o.id}`,
      title: `${text(o.number)} will finish late`,
      body: `${text(o.product)} · due ${day(o.due_date)} · projected late by ${hoursLate(o.lateness_minutes)}`,
      path: '/schedule',
    })),
    more: ['late order', 'late orders'],
  });

  const overdueOrders = data.orders.filter((o) => isActive(o) && o.due_date && day(o.due_date) < today);
  add({
    key: 'orders-overdue',
    tone: 'red',
    icon: Timer,
    count: Math.max(num(data.metrics.overdue), overdueOrders.length),
    title: plural(
      Math.max(num(data.metrics.overdue), overdueOrders.length),
      'overdue manufacturing order',
      'overdue manufacturing orders',
    ),
    body: 'Review progress and delivery commitments.',
    action: 'Review overdue orders',
    path: '/manufacturing',
    rows: overdueOrders.map((o) => ({
      key: `overdue:${o.id}`,
      title: `${text(o.number)} is overdue`,
      body: `${text(o.product)} · due ${day(o.due_date)}`,
      path: '/manufacturing',
    })),
    more: ['overdue order', 'overdue orders'],
  });

  const alerts = data.qualityAlerts;
  add({
    key: 'ncrs-critical',
    tone: 'red',
    icon: ShieldAlert,
    count: num(alerts?.open_critical_ncrs),
    title: `${plural(num(alerts?.open_critical_ncrs), 'critical nonconformance', 'critical nonconformances')} open`,
    body: 'Held stock is waiting for a disposition decision.',
    action: 'Review nonconformances',
    path: '/quality?tab=ncrs',
    rows: [
      {
        key: 'ncrs-critical:summary',
        title: `${plural(num(alerts?.open_critical_ncrs), 'critical nonconformance', 'critical nonconformances')} open`,
        body: 'Held stock is waiting for a disposition decision',
        path: '/quality?tab=ncrs',
        covers: num(alerts?.open_critical_ncrs),
      },
    ],
    more: ['critical nonconformance', 'critical nonconformances'],
  });

  // ---- amber: act soon
  const shortages = data.mrp.filter((m) => num(m.shortage) > 0);
  add({
    key: 'shortages',
    tone: 'amber',
    icon: Package,
    count: shortages.length,
    title:
      shortages.length === 1
        ? `${text(shortages[0].name).split(' · ')[0]} is running low`
        : `${fmt(shortages.length)} materials are running low`,
    body: 'Net requirements exceed released stock and incoming supply.',
    action: 'Review material planning',
    path: '/planning',
    rows: shortages.map((m) => ({
      key: `shortage:${m.id}`,
      title: `${text(m.name).split(' · ')[0]} needs replenishment`,
      body: `${fmt(m.shortage, 3)} ${text(m.uom)} net shortage`,
      path: '/planning',
    })),
    more: ['material short', 'materials short'],
  });

  const notify = (recalls?.active ?? []).filter(
    (r) => r.status === 'CONTAINED' && num(r.pending_customers) > 0,
  );
  add({
    key: 'recall-customers',
    tone: 'amber',
    icon: Network,
    count: num(recalls?.pending_customers),
    title: plural(
      num(recalls?.pending_customers),
      'recalled customer to notify',
      'recalled customers to notify',
    ),
    body: 'Record each customer notification to close the recall.',
    action: 'Open recalls',
    path:
      notify.length === 1
        ? `/traceability?tab=recalls&recall=${encodeURIComponent(notify[0].id)}`
        : '/traceability?tab=recalls',
    rows: notify.map((r) => ({
      key: `recall-customers:${r.id}`,
      title: `Recall ${text(r.number)}: ${plural(num(r.pending_customers), 'customer', 'customers')} to notify`,
      body: `${text(r.severity).toLowerCase()} · ${text(r.title)}`,
      path: `/traceability?tab=recalls&recall=${encodeURIComponent(r.id)}`,
      covers: num(r.pending_customers),
    })),
    more: ['customer to notify', 'customers to notify'],
  });

  add({
    key: 'plans-overdue',
    tone: 'amber',
    icon: Wrench,
    count: num(maintenance?.overdue_plans),
    title: plural(
      num(maintenance?.overdue_plans),
      'preventive plan is overdue',
      'preventive plans are overdue',
    ),
    body: 'Generate the due work orders and schedule the maintenance windows.',
    action: 'Open preventive plans',
    path: '/maintenance?tab=plans',
    rows: (maintenance?.overdue ?? []).map((p) => ({
      key: `plan:${p.id}`,
      title: `${text(p.title)} overdue on ${text(p.machine)}`,
      body: `Preventive plan ${text(p.number)} was due ${day(p.next_due_date)}`,
      path: '/maintenance?tab=plans',
    })),
    more: ['overdue plan', 'overdue plans'],
  });

  add({
    key: 'capa-overdue',
    tone: 'amber',
    icon: ListChecks,
    count: num(alerts?.overdue_capa_actions),
    title: `${plural(num(alerts?.overdue_capa_actions), 'CAPA action is', 'CAPA actions are')} overdue`,
    body: 'Corrective and preventive actions are past their due date.',
    action: 'Open CAPA',
    path: '/quality?tab=capa',
    rows: [
      {
        key: 'capa-overdue:summary',
        title: `${plural(num(alerts?.overdue_capa_actions), 'CAPA action', 'CAPA actions')} overdue`,
        body:
          num(alerts?.my_overdue_capa_actions) > 0
            ? `${fmt(alerts?.my_overdue_capa_actions)} of them assigned to you`
            : 'Corrective and preventive actions past their due date',
        path: '/quality?tab=capa',
        covers: num(alerts?.overdue_capa_actions),
      },
    ],
    more: ['overdue CAPA action', 'overdue CAPA actions'],
  });

  const awaiting = isApprover
    ? data.purchases.filter(
        (p) => p.status === 'SUBMITTED' && p.created_by !== user.id && p.submitted_by !== user.id,
      )
    : [];
  add({
    key: 'purchase-approvals',
    tone: 'amber',
    icon: ShoppingCart,
    count: awaiting.length,
    title: plural(
      awaiting.length,
      'purchase order awaits your approval',
      'purchase orders await your approval',
    ),
    body: 'Approve them in Purchasing before goods can be received.',
    action: 'Open purchasing',
    path: '/purchasing',
    rows: awaiting.map((p: Row) => ({
      key: `po-approval:${p.id}`,
      title: `${text(p.number)} awaits approval`,
      body: `${text(p.supplier) || 'No supplier yet'} · ${text(p.item)}`,
      path: '/purchasing',
    })),
    more: ['purchase order to approve', 'purchase orders to approve'],
  });

  // V24: manual journals the viewer may approve (the server applies the MANUAL_JOURNAL policy and independence).
  const accounting = data.accounting;
  const backdating = data.backdating;
  const periodsPath = '/accounting?tab=periods';
  add({
    key: 'backdating-approvals',
    tone: 'amber',
    icon: BookOpenCheck,
    count: num(backdating?.awaiting_my_approval),
    title: plural(
      num(backdating?.awaiting_my_approval),
      'backdating request awaits your approval',
      'backdating requests await your approval',
    ),
    body: 'Review the requested posting date in Periods.',
    action: 'Review backdating',
    path: periodsPath,
    rows: (backdating?.awaiting ?? []).map((row) => ({
      key: `backdating-approval:${row.id}`,
      title: row.subject_label || row.document_type.toLowerCase().replaceAll('_', ' '),
      body: `${row.requested_by_name} · ${day(row.posting_date)}`,
      path: periodsPath,
    })),
    more: ['backdating request', 'backdating requests'],
  });
  const journals = accounting?.awaiting ?? [];
  add({
    key: 'journal-approvals',
    tone: 'amber',
    icon: BookOpenCheck,
    count: num(accounting?.awaiting_my_approval),
    title: plural(
      num(accounting?.awaiting_my_approval),
      'manual journal awaits your approval',
      'manual journals await your approval',
    ),
    body: 'Approve them to post their entries, or return them to draft.',
    action: 'Open journals',
    path:
      num(accounting?.awaiting_my_approval) === 1 && journals.length === 1
        ? `/accounting?tab=journals&journal=${encodeURIComponent(journals[0].id)}`
        : '/accounting?tab=journals',
    rows: journals.map((j) => ({
      key: `journal-approval:${j.id}`,
      title: `${text(j.number)} awaits approval`,
      body: `${text(j.narration)} · Rs. ${fmt(j.total_debit, 2)} · dated ${day(j.posting_date)}`,
      path: `/accounting?tab=journals&journal=${encodeURIComponent(j.id)}`,
    })),
    more: ['journal to approve', 'journals to approve'],
  });

  const period = data.period_close;
  if (period && !period.closed) {
    const count = num(period.blocking) + num(period.required_open);
    const path = `/accounting?tab=period-close&period=${encodeURIComponent(period.period_end)}`;
    const title = plural(count, 'item blocks period close', 'items block period close');
    const body = `Period ending ${period.period_end}`;
    add({
      key: 'period-close',
      tone: 'amber',
      icon: CalendarClock,
      count,
      title,
      body,
      action: 'Open period close',
      path,
      rows: [{ key: 'period-close:summary', title, body, path, covers: count }],
      more: ['item to review', 'items to review'],
    });
  }

  // V79: fiscal years that ended more than 60 days ago with postings and are not closed, and closing journals the
  // viewer may approve (never their own).
  const yearEnd = data.year_end;
  const overdueYears = yearEnd?.overdue ?? [];
  add({
    key: 'year-end-overdue',
    tone: 'amber',
    icon: CalendarClock,
    count: overdueYears.length,
    title: plural(overdueYears.length, 'fiscal year is not closed', 'fiscal years are not closed'),
    body: 'Close the year from its checklist so its statements are final and nothing more posts into it.',
    action: 'Open year-end',
    path:
      overdueYears.length === 1
        ? `/accounting?tab=year-end&year=${overdueYears[0].key}`
        : '/accounting?tab=year-end',
    rows: overdueYears.map((y) => ({
      key: `year-end-overdue:${y.key}`,
      title: `Fiscal year ${y.label} ended ${plural(y.days, 'day', 'days')} ago and is not closed`,
      body: `${day(y.start)} – ${day(y.end)}`,
      path: `/accounting?tab=year-end&year=${y.key}`,
    })),
    more: ['fiscal year to close', 'fiscal years to close'],
  });
  const closings = yearEnd?.awaiting ?? [];
  add({
    key: 'year-end-approval',
    tone: 'amber',
    icon: BookOpenCheck,
    count: num(yearEnd?.awaiting_my_approval),
    title: plural(
      num(yearEnd?.awaiting_my_approval),
      'closing journal awaits your approval',
      'closing journals await your approval',
    ),
    body: 'Approving posts the closing journal and closes the fiscal year.',
    action: 'Open year-end',
    path:
      closings.length === 1 ? `/accounting?tab=year-end&year=${closings[0].key}` : '/accounting?tab=year-end',
    rows: closings.map((c) => ({
      key: `year-end-approval:${c.key}`,
      title: 'Closing journal awaiting your approval',
      body: `${text(c.number)} · fiscal year ${text(c.label)} · prepared by ${text(c.prepared_by_name)}`,
      path: `/accounting?tab=year-end&year=${c.key}`,
    })),
    more: ['closing journal to approve', 'closing journals to approve'],
  });

  // V26: customer invoices past their due date with an open amount.
  const receivables = data.receivables;
  const overdueInvoices = receivables?.overdue ?? [];
  add({
    key: 'invoices-overdue',
    tone: 'amber',
    icon: HandCoins,
    count: num(receivables?.overdue_invoices),
    title: plural(
      num(receivables?.overdue_invoices),
      'customer invoice is overdue',
      'customer invoices are overdue',
    ),
    body: `Rs. ${fmt(receivables?.overdue_amount, 2)} is past its due date. Follow up or record the payments.`,
    action: 'Open overdue invoices',
    path:
      num(receivables?.overdue_invoices) === 1 && overdueInvoices.length === 1
        ? `/receivables?status=overdue&invoice=${encodeURIComponent(overdueInvoices[0].id)}`
        : '/receivables?status=overdue',
    rows: overdueInvoices.map((i) => ({
      key: `invoice-overdue:${i.id}`,
      title: `${text(i.number)} is ${plural(num(i.days_overdue), 'day', 'days')} overdue`,
      body: `${text(i.customer)} · Rs. ${fmt(i.open_amount, 2)} open · due ${day(i.due_date)}`,
      path: `/receivables?status=overdue&invoice=${encodeURIComponent(i.id)}`,
    })),
    more: ['overdue invoice', 'overdue invoices'],
  });
  // V46: invoice write-offs the viewer may approve (CUSTOMER_WRITE_OFF policy and independence, applied by the server).
  const settlement = data.receivables_settlement;
  const writeOffs = settlement?.awaiting ?? [];
  add({
    key: 'write-off-approvals',
    tone: 'amber',
    icon: HandCoins,
    count: num(settlement?.write_offs_awaiting_my_approval),
    title: plural(
      num(settlement?.write_offs_awaiting_my_approval),
      'invoice write-off awaits your approval',
      'invoice write-offs await your approval',
    ),
    body: 'Approve them to post the write-offs, or return them to draft.',
    action: 'Open write-offs',
    path:
      num(settlement?.write_offs_awaiting_my_approval) === 1 && writeOffs.length === 1
        ? `/receivables?tab=write-offs&writeOff=${encodeURIComponent(writeOffs[0].id)}`
        : '/receivables?tab=write-offs',
    rows: writeOffs.map((w) => ({
      key: `write-off-approval:${w.id}`,
      title: `${text(w.number)} awaits approval`,
      body: `${text(w.customer)} · ${text(w.invoice_number)} · Rs. ${fmt(w.amount, 2)} · submitted by ${text(w.submitted_by_name)}`,
      path: `/receivables?tab=write-offs&writeOff=${encodeURIComponent(w.id)}`,
    })),
    more: ['write-off to approve', 'write-offs to approve'],
  });

  // V47: customers due for a new dunning level today, and credit holds whose customer has nothing overdue left.
  const dunning = data.dunning;
  const collections = '/receivables?tab=collections';
  add({
    key: 'dunning-due',
    tone: 'amber',
    icon: Mail,
    count: num(dunning?.due_customers),
    title: plural(
      num(dunning?.due_customers),
      'customer is due for a dunning letter',
      'customers are due for a dunning letter',
    ),
    body: `Rs. ${fmt(dunning?.due_amount, 2)} overdue. Preview the letters and issue the collections run.`,
    action: 'Open collections',
    path: collections,
    rows: (dunning?.due ?? []).map((d) => ({
      key: `dunning-due:${text(d.customer_id)}`,
      title: `${text(d.customer)}: ${text(d.level_name)}`,
      body: `${plural(num(d.invoice_count), 'invoice', 'invoices')} · Rs. ${fmt(d.total, 2)} overdue`,
      path: `${collections}&history=${encodeURIComponent(text(d.customer_id))}`,
    })),
    more: ['customer due', 'customers due'],
  });
  add({
    key: 'dunning-holds-clearable',
    tone: 'blue',
    icon: Unlock,
    count: num(dunning?.holds_clearable),
    title: plural(
      num(dunning?.holds_clearable),
      'credit hold can be reviewed',
      'credit holds can be reviewed',
    ),
    body: 'These customers have nothing overdue any more. Lift the dunning hold with a reason.',
    action: 'Open credit holds',
    path: `${collections}&view=holds`,
    rows: (dunning?.holds ?? [])
      .filter((h) => h.clearable)
      .map((h) => ({
        key: `dunning-hold:${h.id}`,
        title: `${text(h.customer)} has nothing overdue`,
        body: `On hold since ${day(h.placed_at)} (${text(h.level_name)})`,
        path: `${collections}&history=${encodeURIComponent(text(h.customer_id))}`,
      })),
    more: ['hold to review', 'holds to review'],
  });
  // V81: this month's completed orders with an unfavourable variance above the threshold, and items without a standard.
  const costing = data.costing;
  const threshold = `${fmt(costing?.threshold_pct)} %`;
  add({
    key: 'costing-variances',
    tone: 'amber',
    icon: Scale,
    count: num(costing?.unfavourable_orders),
    title: plural(
      num(costing?.unfavourable_orders),
      `completed order this month has an unfavourable cost variance above ${threshold}`,
      `completed orders this month have an unfavourable cost variance above ${threshold}`,
    ),
    body:
      'Open the variance drivers: material price and usage, labour rate, efficiency, overhead and yield.' +
      (costing?.truncated ? ' Only the first 500 completed orders of the month are checked here.' : ''),
    action: 'Open variances',
    path: '/costing?tab=variances',
    rows: (costing?.unfavourable ?? []).map((o) => ({
      key: `costing-variance:${o.id}`,
      title: `${text(o.number)} · ${text(o.sku)}: +${fmt(o.variance_pct, 1)} % of standard`,
      // EP-1a: the amount reaches the cost roles only; others see the percentage in the title.
      body:
        'variance' in o
          ? `Rs. ${fmt(o.variance, 2)} over standard · last output ${day(o.completed_on)}`
          : `Last output ${day(o.completed_on)}`,
      path: `/costing?tab=variances&order=${encodeURIComponent(o.id)}`,
    })),
    more: ['order over the threshold', 'orders over the threshold'],
  });
  add({
    key: 'costing-missing-standards',
    tone: 'blue',
    icon: Calculator,
    count: num(costing?.items_without_standard),
    title: plural(
      num(costing?.items_without_standard),
      'item has no approved standard cost',
      'items have no approved standard cost',
    ),
    body: 'Their orders cannot be analysed for variances. Compute and approve a standard from the approved BOM.',
    action: 'Open standard costs',
    path: '/costing?tab=standards',
    rows: [],
    more: ['item without a standard', 'items without a standard'],
  });
  // V125: recipe products whose margin fell below the target after an ingredient price moved.
  const bakery = data.bakery;
  add({
    key: 'margins-below-target',
    tone: 'amber',
    icon: Percent,
    count: num(bakery?.below_margin),
    title: plural(
      num(bakery?.below_margin),
      'baked product is below its target margin',
      'baked products are below their target margin',
    ),
    body: 'An ingredient price moved. Check the recipe cost, or try a new price on the what-if.',
    action: 'Open margins',
    path: '/margins',
    rows: (bakery?.alerts ?? []).map((a) => ({
      key: `margin-alert:${text(a.id)}`,
      title: `${text(a.name)}: ${fmt(a.margin_pct, 1)} % against ${fmt(a.threshold_pct, 0)} %`,
      body: text(a.cause),
      path: '/margins',
    })),
    more: ['product below target', 'products below target'],
  });
  // V128: the leftovers to record at close (or missed on an earlier day), stock near its expiry, and markdown hints.
  const waste = data.waste;
  const shop = user.role === 'ADMIN' || user.role === 'SALES';
  if (waste && shop) {
    const left = waste.leftovers;
    add({
      key: 'waste-leftovers',
      tone: left.overdue ? 'red' : 'amber',
      icon: Trash2,
      count: left.due || left.overdue ? num(left.lots) : 0,
      title: plural(num(left.lots), 'lot left over to record', 'lots left over to record'),
      body: `Rs. ${fmt(left.value, 2)} at cost. Waste each one with a reason, mark it down for tomorrow or keep it.`,
      action: 'Record leftovers',
      path: '/waste?tab=leftovers',
      rows: [],
      more: ['leftover lot', 'leftover lots'],
    });
    add({
      key: 'waste-markdown-hints',
      tone: 'blue',
      icon: Tag,
      count: num(waste.markdown_hints),
      title: plural(
        num(waste.markdown_hints),
        'product may not sell before close: consider a markdown',
        'products may not sell before close: consider a markdown',
      ),
      body: 'More is on the shelf than this weekday usually sells after now.',
      action: 'See the hints',
      path: '/waste?tab=markdowns',
      rows: [],
      more: ['product to mark down', 'products to mark down'],
    });
  }
  const expiring = waste?.expiring;
  add({
    key: 'waste-expiring',
    tone: num(expiring?.expired_lots) ? 'red' : 'amber',
    icon: Hourglass,
    count: num(expiring?.lots),
    title:
      num(expiring?.week_value) > 0
        ? `Rs. ${fmt(expiring?.week_value, 2)} of stock expires this week`
        : plural(num(expiring?.lots), 'lot is near its expiry date', 'lots are near their expiry date'),
    body: num(expiring?.expired_lots)
      ? `${plural(num(expiring?.expired_lots), 'lot has', 'lots have')} already expired. Sell, use or waste them first.`
      : 'Sell or use these first, or mark them down.',
    action: 'Open expiring stock',
    path: '/waste?tab=expiring',
    rows: (expiring?.top ?? []).map((l) => ({
      key: `waste-expiring:${l.lot_id}`,
      title: `${l.name}: ${fmt(l.quantity, 3)} ${l.uom}`,
      body: `${l.lot_number} · ${l.warehouse_name} · ${
        l.days_left === 0 ? 'expires today' : `expires in ${plural(l.days_left, 'day', 'days')}`
      } · Rs. ${fmt(l.value, 2)}`,
      path: '/waste?tab=expiring',
    })),
    more: ['lot near expiry', 'lots near expiry'],
  });
  // V82: timesheets and leave requests the viewer may decide (never their own), and this week's roster crew gaps.
  const workforce = data.workforce;
  add({
    key: 'workforce-timesheets',
    tone: 'amber',
    icon: Timer,
    count: num(workforce?.timesheets_awaiting_my_approval),
    title: plural(
      num(workforce?.timesheets_awaiting_my_approval),
      'timesheet awaits your approval',
      'timesheets await your approval',
    ),
    body: 'Check the attended, productive and overtime hours of the week, then approve or return it.',
    action: 'Open timesheets',
    path: '/workforce?tab=attendance',
    rows: (workforce?.timesheets ?? []).map((t) => ({
      key: `timesheet:${t.id}`,
      title: `${text(t.name)}: week of ${day(t.week_start)}`,
      body: `${fmt(num(t.attended_minutes) / 60, 1)} h attended · ${fmt(num(t.overtime_minutes) / 60, 1)} h overtime`,
      path: `/workforce?tab=attendance&week=${text(t.week_start)}&timesheet=${encodeURIComponent(text(t.employee_id))}`,
    })),
    more: ['timesheet to approve', 'timesheets to approve'],
  });
  add({
    key: 'workforce-leave',
    tone: 'amber',
    icon: CalendarClock,
    count: num(workforce?.leave_awaiting_my_approval),
    title: plural(
      num(workforce?.leave_awaiting_my_approval),
      'leave request awaits your decision',
      'leave requests await your decision',
    ),
    body: 'Approve or reject the requests; approved leave shows on rosters and timesheets.',
    action: 'Open leave',
    path: '/workforce?tab=leave',
    rows: (workforce?.leave ?? []).map((l) => ({
      key: `leave:${l.id}`,
      title: `${text(l.name)}: ${text(l.type_name)}`,
      body: `${day(l.start_date)} – ${day(l.end_date)} · ${fmt(l.days, 1)} days`,
      path: '/workforce?tab=leave',
    })),
    more: ['request to decide', 'requests to decide'],
  });
  add({
    key: 'workforce-gaps',
    tone: 'blue',
    icon: UsersRound,
    count: num(workforce?.roster_gaps),
    title: plural(
      num(workforce?.roster_gaps),
      'shift is short of crew this week',
      'shifts are short of crew this week',
    ),
    body: 'Fewer people are rostered than the routings need. Assign someone or change a day.',
    action: 'Open the roster',
    path: '/workforce?tab=rosters',
    rows: (workforce?.gaps ?? []).map((g) => ({
      key: `gap:${text(g.machine_id)}:${text(g.pattern_id)}:${text(g.date)}`,
      title: `${text(g.machine_code)} ${text(g.pattern_code)} on ${day(g.date)}`,
      body: `${fmt(g.scheduled)} of ${fmt(g.required)} rostered`,
      path: `/workforce?tab=rosters&machine=${encodeURIComponent(text(g.machine_id))}`,
    })),
    more: ['gap', 'gaps'],
  });
  // V84: till sessions counted outside the register threshold, and sessions left open from an earlier business date.
  const pos = data.pos;
  add({
    key: 'pos-review',
    tone: 'amber',
    icon: ScanBarcode,
    count: num(pos?.review_sessions),
    title: plural(
      num(pos?.review_sessions),
      'till count awaits a manager review',
      'till counts await a manager review',
    ),
    body: 'The counted cash differs from the expected amount by more than the register threshold.',
    action: 'Open cash-count review',
    path: '/pos?tab=sessions&shiftFilter=review',
    rows: [],
    more: ['session to review', 'sessions to review'],
  });
  add({
    key: 'pos-stale',
    tone: 'blue',
    icon: ScanBarcode,
    count: num(pos?.stale_sessions),
    title: plural(
      num(pos?.stale_sessions),
      'till session is still open from an earlier day',
      'till sessions are still open from an earlier day',
    ),
    body: 'Close and count the session so its sales post to the right business date.',
    action: 'Open earlier shifts',
    path: '/pos?tab=sessions&shiftFilter=stale',
    rows: [],
    more: ['open session', 'open sessions'],
  });
  // V131: online cake requests waiting for the shop's answer, and deposits customers say they transferred.
  const portal = data.cake_portal;
  add({
    key: 'cake-portal-requests',
    tone: 'amber',
    icon: ShoppingCart,
    count: user.role === 'ADMIN' || user.role === 'SALES' ? num(portal?.requested) : 0,
    title: plural(
      num(portal?.requested),
      'online cake request awaits an answer',
      'online cake requests await an answer',
    ),
    body: portal?.oldest_requested
      ? `The oldest came in ${day(portal.oldest_requested)}. Accept, decline or propose a change.`
      : 'Accept, decline or propose a change.',
    action: 'Open online requests',
    path: '/pos?tab=online-cakes',
    rows: [],
    more: ['online request', 'online requests'],
  });
  add({
    key: 'cake-portal-transfers',
    tone: 'blue',
    icon: Landmark,
    count: user.role === 'ADMIN' || user.role === 'FINANCE' ? num(portal?.transfers_reported) : 0,
    title: plural(
      num(portal?.transfers_reported),
      'online cake deposit was transferred: verify it',
      'online cake deposits were transferred: verify them',
    ),
    body: 'Match each against the bank statement; the cake is then booked.',
    action: 'Verify deposits',
    path: '/pos?tab=online-cakes',
    rows: [],
    more: ['deposit to verify', 'deposits to verify'],
  });
  // V126: shop servers offline, a recent sync with sales to review, a shop server that needs an update.
  for (const group of shopServerGroups(data.shop_servers, now)) add(group);
  // V27: supplier payments the viewer may approve (SUPPLIER_PAYMENT policy and independence, applied by the server),
  // and open supplier invoices past their due date.
  const payables = data.payables;
  const payments = payables?.awaiting ?? [];
  add({
    key: 'payment-approvals',
    tone: 'amber',
    icon: HandCoins,
    count: num(payables?.awaiting_my_approval),
    title: plural(
      num(payables?.awaiting_my_approval),
      'supplier payment awaits your approval',
      'supplier payments await your approval',
    ),
    body: 'Approve them to post the payments, or return them to draft.',
    action: 'Open payments',
    path:
      num(payables?.awaiting_my_approval) === 1 && payments.length === 1
        ? `/payables?tab=payments&payment=${encodeURIComponent(payments[0].id)}`
        : '/payables?tab=payments',
    rows: payments.map((p) => ({
      key: `payment-approval:${p.id}`,
      title: `${text(p.number)} awaits approval`,
      body: `${text(p.supplier)} · Rs. ${fmt(p.amount, 2)} · dated ${day(p.payment_date)}`,
      path: `/payables?tab=payments&payment=${encodeURIComponent(p.id)}`,
    })),
    more: ['payment to approve', 'payments to approve'],
  });
  add({
    key: 'payables-overdue',
    tone: 'amber',
    icon: HandCoins,
    count: num(payables?.overdue),
    title: plural(num(payables?.overdue), 'supplier invoice is overdue', 'supplier invoices are overdue'),
    body: 'Open supplier invoices are past their due date.',
    action: 'Open invoices',
    path: '/payables?tab=invoices',
    rows: [
      {
        key: 'payables-overdue:summary',
        title: `Rs. ${fmt(payables?.overdue_amount, 2)} overdue to suppliers`,
        body: num(payables?.due_soon)
          ? `${plural(num(payables?.due_soon), 'more invoice falls', 'more invoices fall')} due in the next 7 days`
          : 'Pay them in a payment run or from the invoice.',
        path: '/payables?tab=invoices',
        covers: num(payables?.overdue),
      },
    ],
    more: ['overdue invoice', 'overdue invoices'],
  });
  // V48: supplier write-offs the viewer may approve (SUPPLIER_WRITE_OFF policy and independence, applied by the
  // server), and supplier advances still open long after their payment (refund, apply or write them off).
  const payablesSettlement = data.payables_settlement;
  const supplierWriteOffs = payablesSettlement?.awaiting ?? [];
  add({
    key: 'supplier-write-off-approvals',
    tone: 'amber',
    icon: HandCoins,
    count: num(payablesSettlement?.awaiting_my_approval),
    title: plural(
      num(payablesSettlement?.awaiting_my_approval),
      'supplier write-off awaits your approval',
      'supplier write-offs await your approval',
    ),
    body: 'Approve them to post the write-offs, or return them to draft.',
    action: 'Open write-offs',
    path:
      num(payablesSettlement?.awaiting_my_approval) === 1 && supplierWriteOffs.length === 1
        ? `/payables?tab=write-offs&writeOff=${encodeURIComponent(supplierWriteOffs[0].id)}`
        : '/payables?tab=write-offs',
    rows: supplierWriteOffs.map((w) => ({
      key: `supplier-write-off-approval:${w.id}`,
      title: `${text(w.number)} awaits approval`,
      body: `${text(w.supplier)} · Rs. ${fmt(w.amount, 2)} · ${w.kind === 'ADVANCE' ? 'unused advance' : 'invoice remainder'}`,
      path: `/payables?tab=write-offs&writeOff=${encodeURIComponent(w.id)}`,
    })),
    more: ['write-off to approve', 'write-offs to approve'],
  });
  const supplierAdvances = payablesSettlement?.advances ?? [];
  add({
    key: 'supplier-advances-old',
    tone: 'blue',
    icon: HandCoins,
    count: num(payablesSettlement?.old_advances),
    title: plural(
      num(payablesSettlement?.old_advances),
      `supplier advance is open over ${num(payablesSettlement?.old_advance_days) || 60} days`,
      `supplier advances are open over ${num(payablesSettlement?.old_advance_days) || 60} days`,
    ),
    body: `Rs. ${fmt(payablesSettlement?.old_advances_amount, 2)} paid in advance is not yet applied. Apply it, record a refund or write it off.`,
    action: 'Open payments',
    path: '/payables?tab=payments',
    rows: supplierAdvances.map((p) => ({
      key: `supplier-advance-old:${p.id}`,
      title: `${text(p.number)} · Rs. ${fmt(p.open_amount, 2)} advance open`,
      body: `${text(p.supplier)} · paid ${day(p.payment_date)}`,
      path: `/payables?tab=payments&payment=${encodeURIComponent(p.id)}`,
    })),
    more: ['old advance', 'old advances'],
  });

  // V80: bank accounts not reconciled for more than 35 days, unmatched statement lines and reconciliations the viewer
  // may approve (a second person when the finaliser recorded adjustment journals).
  const banking = data.banking;
  const bankLabel = (b: Row) => `${text(b.bank_name)} ··${text(b.account_last4)}`;
  const bankPath = (b: Row) => `/accounting?tab=bank-reconciliation&bankAccount=${encodeURIComponent(b.id)}`;
  add({
    key: 'bank-reconciliations-approval',
    tone: 'amber',
    icon: Landmark,
    count: num(banking?.awaiting_my_approval),
    title: plural(
      num(banking?.awaiting_my_approval),
      'bank reconciliation awaits your approval',
      'bank reconciliations await your approval',
    ),
    body: 'The finaliser recorded adjustment journals; a second person approves the reconciliation.',
    action: 'Open bank reconciliation',
    path: '/accounting?tab=bank-reconciliation',
    rows: (banking?.awaiting ?? []).map((r) => ({
      key: `bank-reconciliation-approval:${r.id}`,
      title: `${text(r.number)} awaits approval`,
      body: `${bankLabel(r)} · statement to ${day(r.end_date)}`,
      path: `/accounting?tab=bank-reconciliation&reconciliation=${encodeURIComponent(r.id)}`,
    })),
    more: ['reconciliation to approve', 'reconciliations to approve'],
  });
  add({
    key: 'bank-accounts-stale',
    tone: 'amber',
    icon: Landmark,
    count: num(banking?.stale_count),
    title: plural(
      num(banking?.stale_count),
      `bank account not reconciled for more than ${num(banking?.stale_days) || 35} days`,
      `bank accounts not reconciled for more than ${num(banking?.stale_days) || 35} days`,
    ),
    body: 'Import the latest statement, match it and finalise a reconciliation.',
    action: 'Open bank reconciliation',
    path: '/accounting?tab=bank-reconciliation',
    rows: (banking?.stale ?? []).map((b) => ({
      key: `bank-account-stale:${b.id}`,
      title: `Bank account ${bankLabel(b)} not reconciled for ${fmt(b.days)} days`,
      body: `Last reconciled ${day(b.since)} · ${text(b.account_code)}`,
      path: bankPath(b),
    })),
    more: ['bank account', 'bank accounts'],
  });
  add({
    key: 'bank-lines-unmatched',
    tone: 'blue',
    icon: Landmark,
    count: num(banking?.unmatched_lines),
    title: plural(num(banking?.unmatched_lines), 'statement line unmatched', 'statement lines unmatched'),
    body: 'Confirm the suggested matches, match by hand or record bank charges and interest.',
    action: 'Open bank reconciliation',
    path: '/accounting?tab=bank-reconciliation',
    rows: (banking?.unmatched ?? []).map((b) => ({
      key: `bank-lines-unmatched:${b.id}`,
      title: `${plural(num(b.unmatched), 'statement line', 'statement lines')} unmatched on ${bankLabel(b)}`,
      body: text(b.account_code),
      path: bankPath(b),
    })),
    more: ['bank account', 'bank accounts'],
  });

  const late = data.purchases.filter(
    (p) => ['APPROVED', 'PARTIAL'].includes(text(p.status)) && p.due_date && day(p.due_date) < today,
  );
  add({
    key: 'deliveries-late',
    tone: 'amber',
    icon: Truck,
    count: late.length,
    title: plural(late.length, 'supplier delivery is late', 'supplier deliveries are late'),
    body: 'Approved purchase orders are past their expected delivery date.',
    action: 'Open purchasing',
    path: '/purchasing',
    rows: late.map((p: Row) => ({
      key: `po-late:${p.id}`,
      title: `${text(p.number)} delivery is late`,
      body: `${text(p.supplier)} · expected ${day(p.due_date)}`,
      path: '/purchasing',
    })),
    more: ['late delivery', 'late deliveries'],
  });

  // V16: orders, operations, maintenance windows or downtime changed after the published schedule was created.
  const changes = num(schedule?.changes_since_publish);
  if (user.role === 'ADMIN' || user.role === 'PLANNER')
    add({
      key: 'schedule-stale',
      tone: 'amber',
      icon: CalendarClock,
      count: schedule?.published && changes > 0 ? 1 : 0,
      title: 'The published schedule may be out of date',
      body: `${plural(changes, 'change', 'changes')} to orders, operations, maintenance, downtime or calendars since it was run. Run the scheduler again.`,
      action: 'Open production schedule',
      path: '/schedule',
      rows: [
        {
          key: 'schedule-stale:summary',
          title: 'The published schedule may be out of date',
          body: `${plural(changes, 'change', 'changes')} since ${text(schedule?.published?.number)} was run`,
          path: '/schedule',
        },
      ],
      more: ['', ''],
    });

  // ---- blue: routine work waiting
  const pending = data.inspections.filter((i) => i.status === 'PENDING');
  add({
    key: 'inspections',
    tone: 'blue',
    icon: ClipboardCheck,
    count: Math.max(num(data.metrics.pending_qc), pending.length),
    title: plural(
      Math.max(num(data.metrics.pending_qc), pending.length),
      'inspection awaits review',
      'inspections await review',
    ),
    body: 'Quarantined stock needs a quality decision.',
    action: 'Open quality control',
    path: '/quality',
    rows: pending.map((q) => ({
      key: `inspection:${q.id}`,
      title: `${text(q.item)} awaiting inspection`,
      body: `Lot ${text(q.lot)}`,
      path: '/quality',
    })),
    more: ['inspection waiting', 'inspections waiting'],
  });

  // V24: accounts created from codes found in posted data, waiting for a finance user's review.
  add({
    key: 'accounts-review',
    tone: 'blue',
    icon: BookOpenCheck,
    count: num(data.accounting?.needs_review),
    title: plural(
      num(data.accounting?.needs_review),
      'ledger account needs review',
      'ledger accounts need review',
    ),
    body: 'Check the name, type and parent of accounts found in posted entries.',
    action: 'Open the chart of accounts',
    path: '/accounting',
    rows: [
      {
        key: 'accounts-review:summary',
        title: plural(
          num(data.accounting?.needs_review),
          'ledger account needs review',
          'ledger accounts need review',
        ),
        body: 'Created from codes found in posted entries',
        path: '/accounting',
        covers: num(data.accounting?.needs_review),
      },
    ],
    more: ['account to review', 'accounts to review'],
  });

  // V46: customer advances held longer than the refundable period (refund or apply them).
  const advances = settlement?.refundable ?? [];
  add({
    key: 'refundable-advances',
    tone: 'blue',
    icon: HandCoins,
    count: num(settlement?.refundable_advances),
    title: plural(
      num(settlement?.refundable_advances),
      'customer advance is unapplied',
      'customer advances are unapplied',
    ),
    body: `Rs. ${fmt(settlement?.refundable_amount, 2)} held for more than ${fmt(settlement?.refundable_after_days)} days. Apply it to invoices or refund it.`,
    action: 'Open receipts',
    path: '/receivables?tab=receipts',
    rows: advances.map((r) => ({
      key: `refundable-advance:${r.id}`,
      title: `${text(r.number)} has Rs. ${fmt(r.unallocated_amount, 2)} unapplied`,
      body: `${text(r.customer)} · received ${day(r.receipt_date)} · ${plural(num(r.days_held), 'day', 'days')} ago`,
      path: `/receivables?tab=receipts&receipt=${encodeURIComponent(r.id)}`,
    })),
    more: ['advance', 'advances'],
  });

  // V26: delivered quantities not yet on any customer invoice.
  const ready = num(receivables?.ready_to_invoice);
  add({
    key: 'invoices-ready',
    tone: 'blue',
    icon: FileText,
    count: ready,
    title: plural(ready, 'delivery is ready to invoice', 'deliveries are ready to invoice'),
    body: `Delivered to ${plural(num(receivables?.ready_customers), 'customer', 'customers')} and not yet on an invoice.`,
    action: 'Create invoices',
    path: '/receivables',
    rows: [
      {
        key: 'invoices-ready:summary',
        title: plural(ready, 'delivery is ready to invoice', 'deliveries are ready to invoice'),
        body: `${plural(num(receivables?.ready_customers), 'customer', 'customers')} · ${plural(num(receivables?.drafts), 'draft invoice', 'draft invoices')} waiting`,
        path: '/receivables',
        covers: ready,
      },
    ],
    more: ['delivery to invoice', 'deliveries to invoice'],
  });

  const statutory = data.tax_compliance;
  if (statutory && (user.role === 'ADMIN' || user.role === 'FINANCE')) {
    const path = '/accounting?tab=taxes&taxSection=';
    const pending = statutory.pending_version;
    add({
      key: 'statutory-tax',
      tone: 'blue',
      icon: FileText,
      count: statutory.attention,
      title: plural(
        statutory.attention,
        'statutory tax item needs review',
        'statutory tax items need review',
      ),
      body: 'Review regime updates, expiring withholding exemptions and outstanding schedule exports.',
      action: 'Open taxes',
      path: path + 'regimes',
      rows: [
        ...(pending
          ? [
              {
                key: 'statutory-tax:version',
                title: `Regime version ${pending.id} is available`,
                body: `${pending.title} · effective ${pending.effective_from}`,
                path: path + 'regimes',
              },
            ]
          : []),
        ...statutory.expiring_exemptions.map((entry) => ({
          key: `statutory-tax:exemption:${entry.id}`,
          title: `${text(entry.name)} withholding exemption expires soon`,
          body: `Valid to ${text(entry.exemption_to)}`,
          path: path + 'withholding&whtShow=expiring',
        })),
        ...statutory.unexported_schedules.map((entry) => ({
          key: `statutory-tax:schedule:${entry.schedule}`,
          title: `${entry.title} is ready to export`,
          body: `${statutory.schedule_period.from} to ${statutory.schedule_period.to}`,
          path:
            path +
            `schedules&taxSchedule=${entry.path}&taxFrom=${statutory.schedule_period.from}&taxTo=${statutory.schedule_period.to}`,
        })),
      ],
      more: ['tax item', 'tax items'],
    });
  }

  // V83: BOM and routing drafts an industry starter package created that nobody has approved yet.
  const starter = data.industry_packages;
  const starterDrafts = num(starter?.waiting_drafts);
  const starterBoms = num(starter?.boms) > 0;
  add({
    key: 'starter-drafts',
    tone: 'blue',
    icon: ListChecks,
    count: starterDrafts,
    title: plural(
      starterDrafts,
      'draft created by a starter package is still waiting for review',
      'drafts created by a starter package are still waiting for review',
    ),
    body: 'Check quantities, work centers and times against your process, then approve the ones you use.',
    action: starterBoms ? 'Open BOMs' : 'Open routings',
    path: starterBoms ? '/boms' : '/routings',
    rows: (starter?.drafts ?? []).map((d) => ({
      key: `starter-draft:${d.kind}:${d.id}`,
      title: `${d.kind === 'BOM' ? 'BOM' : 'Routing'} ${text(d.label)} is a draft`,
      body: `${text(d.package_name)} ${text(d.package_version)} · applied ${day(d.applied_at)}`,
      path: d.kind === 'BOM' ? '/boms' : '/routings',
    })),
    more: ['draft', 'drafts'],
  });

  const total = groups.reduce((sum, g) => sum + g.count, 0);
  return { groups, total, caughtUp: total === 0 };
}
