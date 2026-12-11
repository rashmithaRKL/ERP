import { useState } from 'react';
import type { FormEvent } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { ArrowDownToLine, ExternalLink, LoaderCircle, Save, TriangleAlert } from 'lucide-react';
import { useUrlParams } from '../../app/urlState';
import { useWorkspace } from '../../app/workspace';
import { Panel, Table } from '../../components';
import { request } from '../../lib/api';
import type { Row, Value } from '../../lib/api';
import { date, money, text } from '../../lib/format';
import { download, params } from '../admin/api';
import { QueryState } from '../admin/shared';
import { TAX } from './api';

type Profile = {
  company_tin: string | null;
  vat_filing: 'MONTHLY' | 'QUARTERLY';
  sscl_activity: string;
  sscl_liable_percent: number;
  activities: Record<string, string>;
  configured: boolean;
  current_period: string;
  sources: string[];
  disclaimer: string;
};

type ScheduleFile = { schedule: string; name: string; rows: number; cages: string; file_name: string | null };
type VatReturn = {
  period: string;
  period_code: string;
  currency: string;
  cages: Row[];
  payable: Value;
  refund: Value;
  schedules: ScheduleFile[];
  warnings: string[];
  due: Row[];
  thresholds: Record<string, Value>;
  frequency_note?: string;
  disclaimer: string;
};
type Sscl = {
  quarter: string;
  activity: string;
  liable_percent: Value;
  months: Row[];
  turnover: Value;
  liable: Value;
  levy: Value;
  levy_charged_on_invoices: Value;
  return_due: string;
  registration_required: boolean;
  quarter_threshold: Value;
  year_threshold: Value;
  notes: string[];
};

/** IRD period code: two-digit year, quarter, then the month of the quarter (1–3) or 0 for the whole quarter. */
export function periodCode(month: string, quarterly: boolean) {
  const [year, m] = month.split('-').map(Number);
  if (!year || !m) return '';
  const quarter = Math.floor((m - 1) / 3) + 1;
  return `${String(year % 100).padStart(2, '0')}${quarter}${quarterly ? 0 : ((m - 1) % 3) + 1}`;
}

/** The first month of an IRD period code as YYYY-MM, for the month picker. */
export function codeMonth(code: string) {
  const match = /^(\d{2})([1-4])([0-3])$/.exec(code);
  if (!match) return '';
  const month = (Number(match[2]) - 1) * 3 + Math.max(Number(match[3]), 1);
  return `20${match[1]}-${String(month).padStart(2, '0')}`;
}

const sourceLink = (source: string) => {
  const at = source.lastIndexOf(' http');
  return at < 0
    ? { label: source, href: '' }
    : { label: source.slice(0, at).replace(/:$/, ''), href: source.slice(at + 1) };
};

/** Accounting → Taxes → IRD filing (FINANCE plan; FINANCE and ADMIN). */
export function IrdFiling() {
  const profile = useQuery({
    queryKey: [TAX, 'ird', 'profile'],
    queryFn: () => request<Profile>('/tax/ird/profile'),
  });
  return (
    <QueryState pending={profile.isPending} error={profile.error} retry={() => profile.refetch()}>
      {profile.data && (
        <>
          <ProfilePanel key={JSON.stringify(profile.data)} profile={profile.data} />
          <FilingPanels profile={profile.data} />
        </>
      )}
    </QueryState>
  );
}

function ProfilePanel({ profile }: { profile: Profile }) {
  const { notify } = useWorkspace();
  const client = useQueryClient();
  const [tin, setTin] = useState(profile.company_tin ?? '');
  const [filing, setFiling] = useState<string>(profile.vat_filing);
  const [activity, setActivity] = useState(profile.sscl_activity);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [key, setKey] = useState(() => crypto.randomUUID());
  const valid = tin === '' || /^\d{9}$/.test(tin);

  async function save(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    if (!valid) return;
    setBusy(true);
    setError('');
    try {
      await request('/tax/ird/profile', { companyTin: tin, vatFiling: filing, ssclActivity: activity }, key);
      setKey(crypto.randomUUID());
      notify('IRD filing profile saved.');
      await client.invalidateQueries({ queryKey: [TAX, 'ird'] });
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <Panel
      title="IRD filing profile"
      subtitle="Used to name the VAT schedule files and to compute SSCL. Sri Lanka Inland Revenue Department formats."
    >
      <form className="tax-settings-form" onSubmit={save}>
        <div className="adm-form-grid">
          <label className="field">
            <span>Company TIN</span>
            <input
              inputMode="numeric"
              maxLength={9}
              value={tin}
              placeholder="Nine digits"
              aria-invalid={!valid}
              onChange={(e) => setTin(e.target.value.replace(/\D/g, ''))}
            />
            {!valid && <small className="form-error">The TIN has nine digits.</small>}
          </label>
          <label className="field">
            <span>VAT return</span>
            <select value={filing} onChange={(e) => setFiling(e.target.value)}>
              <option value="MONTHLY">Monthly</option>
              <option value="QUARTERLY">Quarterly</option>
            </select>
          </label>
          <label className="field">
            <span>SSCL activity</span>
            <select value={activity} onChange={(e) => setActivity(e.target.value)}>
              {Object.entries(profile.activities).map(([value, label]) => (
                <option key={value} value={value}>
                  {label}
                </option>
              ))}
            </select>
          </label>
        </div>
        {error && (
          <div className="form-error" role="alert">
            {error}
          </div>
        )}
        <div className="tax-settings-foot">
          <span className="adm-muted">{profile.disclaimer}</span>
          <button className="button primary" disabled={busy || !valid}>
            {busy ? <LoaderCircle className="spin" size={15} /> : <Save size={15} />}
            Save profile
          </button>
        </div>
      </form>
    </Panel>
  );
}

function FilingPanels({ profile }: { profile: Profile }) {
  const [url, update] = useUrlParams();
  const { notify, refresh } = useWorkspace();
  const code = url.get('irdPeriod') ?? profile.current_period;
  const month = codeMonth(code);
  const quarterly = code.endsWith('0');
  const [carry, setCarry] = useState('');
  const [busy, setBusy] = useState('');
  const vat = useQuery({
    queryKey: [TAX, 'ird', 'vat', code, carry],
    queryFn: () =>
      request<VatReturn>(`/tax/ird/vat-return${params({ period: code, broughtForward: carry })}`),
    enabled: !!month,
  });
  const sscl = useQuery({
    queryKey: [TAX, 'ird', 'sscl', code],
    queryFn: () => request<Sscl>(`/tax/ird/sscl-return${params({ period: code })}`),
    enabled: !!month,
  });

  async function get(file: ScheduleFile) {
    setBusy(file.schedule);
    try {
      await download(
        `/tax/ird/schedules/${file.schedule}${params({ period: code })}`,
        file.file_name ?? `VAT_SCHEDULE${file.schedule}.csv`,
      );
      notify(`${file.name} downloaded.`);
      await refresh();
    } catch (error) {
      notify((error as Error).message);
    } finally {
      setBusy('');
    }
  }

  const v = vat.data;
  const s = sscl.data;
  return (
    <>
      <Panel
        title={v ? `VAT return · ${v.period}` : 'VAT return'}
        subtitle="Cages of IRD form Asmt_VAT_001_E, prepared for review before filing on the IRD e-Services portal"
      >
        <div className="adm-toolbar">
          <div className="adm-filters">
            <label className="adm-date">
              Return
              <select
                value={quarterly ? 'Q' : 'M'}
                onChange={(e) => update({ irdPeriod: periodCode(month, e.target.value === 'Q') })}
              >
                <option value="M">Monthly</option>
                <option value="Q">Quarterly</option>
              </select>
            </label>
            <label className="adm-date">
              {quarterly ? 'Quarter of' : 'Month'}
              <input
                type="month"
                value={month}
                onChange={(e) =>
                  e.target.value && update({ irdPeriod: periodCode(e.target.value, quarterly) })
                }
              />
            </label>
            <label className="adm-date">
              Brought forward (cage 10)
              <input
                inputMode="decimal"
                value={carry}
                placeholder="0.00"
                onChange={(e) => setCarry(e.target.value.replace(/[^\d.]/g, ''))}
              />
            </label>
          </div>
        </div>
        <QueryState pending={vat.isPending} error={vat.error} retry={() => vat.refetch()}>
          {v && (
            <>
              <div className="adm-actions">
                <span className="adm-chip">
                  Tax payable (cage 16) <strong>{money(v.payable)}</strong>
                </span>
                <span className="adm-chip">
                  Refund (cage 15) <strong>{money(v.refund)}</strong>
                </span>
                <span className="adm-chip">
                  Period code <strong>{v.period_code}</strong>
                </span>
              </div>
              {[...(v.frequency_note ? [v.frequency_note] : []), ...v.warnings].map((w) => (
                <p className="adm-note ird-warning" role="status" key={w}>
                  <TriangleAlert size={14} aria-hidden="true" /> {w}
                </p>
              ))}
              <Table
                compact
                label="VAT return cages"
                pageSize={30}
                rows={v.cages.map((c, i) => ({ ...c, id: String(i) }))}
                columns={[
                  { label: 'Part', render: (r) => text(r.part) },
                  { label: 'Cage', render: (r) => <strong>{text(r.cage)}</strong> },
                  { label: 'Description', render: (r) => text(r.label) },
                  { label: 'Amount', className: 'num', render: (r) => money(r.value) },
                  { label: 'Note', render: (r) => text(r.note) || '—' },
                ]}
              />
              <h3 className="ird-heading">Schedules for upload</h3>
              <Table
                compact
                label="IRD VAT schedules"
                rows={v.schedules.map((f) => ({ ...f, id: f.schedule }) as Row)}
                columns={[
                  { label: 'Schedule', render: (r) => text(r.name) },
                  { label: 'Records', className: 'num', render: (r) => text(r.rows) },
                  { label: 'Return cages', render: (r) => text(r.cages) },
                  { label: 'File name', render: (r) => text(r.file_name) || 'Add the company TIN' },
                  {
                    label: 'Download',
                    render: (r) => {
                      const file = v.schedules.find((f) => f.schedule === r.schedule)!;
                      return (
                        <button
                          type="button"
                          className="button secondary small"
                          disabled={!file.file_name || busy === file.schedule}
                          onClick={() => get(file)}
                        >
                          <ArrowDownToLine size={14} /> {busy === file.schedule ? 'Preparing…' : 'CSV'}
                        </button>
                      );
                    },
                  },
                ]}
              />
              <h3 className="ird-heading">Due dates</h3>
              <Table
                compact
                label="IRD due dates"
                pageSize={30}
                rows={v.due.map((d, i) => ({ ...d, id: String(i) }))}
                columns={[
                  { label: 'Tax', render: (r) => text(r.tax) },
                  { label: 'Payment code', render: (r) => text(r.payment_code) || '—' },
                  { label: 'What', render: (r) => text(r.what) },
                  { label: 'Due', render: (r) => date(r.due) },
                  {
                    label: 'Amount',
                    className: 'num',
                    render: (r) => (r.amount == null ? '—' : money(r.amount)),
                  },
                  { label: 'Status', render: (r) => (r.status === 'PAST' ? 'Date passed' : 'Upcoming') },
                ]}
              />
              <p className="adm-note">
                A due date on a non-working day must be met on the working day before it. Payments are not
                tracked here. VAT registration threshold: LKR 15 million a quarter or LKR 60 million in twelve
                months (supplies this quarter {money(v.thresholds.vat_quarter_supplies)}, last twelve months{' '}
                {money(v.thresholds.vat_year_supplies)}).
              </p>
            </>
          )}
        </QueryState>
      </Panel>
      <Panel
        title={s ? `SSCL return · ${s.quarter}` : 'SSCL return'}
        subtitle="Social Security Contribution Levy at 2.5% of liable turnover, paid monthly by the 20th, returned quarterly"
      >
        <QueryState pending={sscl.isPending} error={sscl.error} retry={() => sscl.refetch()}>
          {s && (
            <>
              <div className="adm-actions">
                <span className="adm-chip">
                  Turnover <strong>{money(s.turnover)}</strong>
                </span>
                <span className="adm-chip">
                  Liable ({text(s.liable_percent)}%) <strong>{money(s.liable)}</strong>
                </span>
                <span className="adm-chip">
                  SSCL <strong>{money(s.levy)}</strong>
                </span>
                <span className="adm-chip">
                  Return due <strong>{date(s.return_due)}</strong>
                </span>
              </div>
              {s.registration_required && (
                <p className="adm-note ird-warning" role="status">
                  <TriangleAlert size={14} aria-hidden="true" /> Turnover exceeds the SSCL registration
                  threshold ({money(s.quarter_threshold)} a quarter or {money(s.year_threshold)} in four
                  quarters).
                </p>
              )}
              <Table
                compact
                label="SSCL by month"
                rows={s.months.map((m, i) => ({ ...m, id: String(i) }))}
                columns={[
                  { label: 'Month', render: (r) => text(r.month) },
                  { label: 'Turnover', className: 'num', render: (r) => money(r.turnover) },
                  { label: 'Liable', className: 'num', render: (r) => money(r.liable) },
                  { label: 'SSCL', className: 'num', render: (r) => money(r.levy) },
                  { label: 'Payment due', render: (r) => date(r.due) },
                ]}
              />
              {s.notes.map((n) => (
                <p className="adm-note" key={n}>
                  {n}
                </p>
              ))}
            </>
          )}
        </QueryState>
      </Panel>
      <Panel
        title="IRD sources"
        subtitle="Read on 11 December 2026. Check the IRD portal for the latest templates."
      >
        <ul className="ird-sources">
          {profile.sources.map((source) => {
            const { label, href } = sourceLink(source);
            return (
              <li key={source}>
                {href ? (
                  <a href={href} target="_blank" rel="noreferrer">
                    {label} <ExternalLink size={12} aria-hidden="true" />
                  </a>
                ) : (
                  label
                )}
              </li>
            );
          })}
        </ul>
      </Panel>
    </>
  );
}
