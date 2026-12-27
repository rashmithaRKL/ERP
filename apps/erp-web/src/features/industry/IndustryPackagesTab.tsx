import { useId, useMemo, useRef, useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { Link } from 'react-router-dom';
import { Boxes, History, Info, LoaderCircle, PackagePlus, TriangleAlert } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Overlay, Panel } from '../../components';
import { request } from '../../lib/api';
import { ADMIN, dateTime, useAdminPaged, useInvalidateAdmin } from '../admin/api';
import { LoadMore, QueryState, Tone } from '../admin/shared';
import {
  applyBody,
  BASE,
  contentTotal,
  defaultSections,
  excludable,
  filterEntries,
  objectLink,
  previewPath,
  STATUS_LABEL,
  STATUS_TONE,
  STATUSES,
  toggleExclude,
  totalsLine,
} from './industry';
import type {
  Application,
  ApplicationDetail,
  ApplyResult,
  PackageCard,
  PackageList,
  Preview,
  SectionInfo,
  Selection,
} from './industry';
import './industry.css';

/**
 * Administration → Industry packages (V83, ADMIN): read-only starter packages per industry. Preview what a version
 * would add to this workspace, choose sections, map work-center types to existing work centers, exclude conflicts and
 * apply it once; BOMs and routings arrive as drafts for review. The applied history links to what was created.
 */
export function IndustryPackagesTab() {
  const { data } = useWorkspace();
  const list = useQuery({
    queryKey: [ADMIN, 'industry-packages'],
    queryFn: () => request<PackageList>(BASE),
  });
  const [wizard, setWizard] = useState<{ card: PackageCard; version: string }>();
  const [history, setHistory] = useState<string | null>(null);
  const readOnly = !!data?.licence?.readOnly;
  const packages = list.data?.items ?? [];
  return (
    <Panel
      title="Industry starter packages"
      subtitle="Ready-made item templates, draft BOMs and routings, quality and maintenance plans for an industry. Preview first: nothing changes until you apply, existing records are never overwritten, and BOMs and routings arrive as drafts."
      action={
        <button className="button secondary small" onClick={() => setHistory('')}>
          <History size={14} />
          Applied history
        </button>
      }
    >
      <QueryState pending={list.isPending} error={list.error} retry={() => void list.refetch()}>
        {packages.length === 0 ? (
          <div className="adm-state">No starter packages are installed.</div>
        ) : (
          <ul className="ipk-cards" aria-label="Starter packages">
            {packages.map((card) => (
              <PackageCardView
                key={card.code}
                card={card}
                readOnly={readOnly}
                onPreview={(version) => setWizard({ card, version })}
                onHistory={() => setHistory(card.code)}
              />
            ))}
          </ul>
        )}
      </QueryState>
      <AnimatePresence>
        {wizard && (
          <PreviewDialog
            key={`${wizard.card.code}@${wizard.version}`}
            card={wizard.card}
            version={wizard.version}
            sections={list.data?.sections ?? []}
            onClose={() => setWizard(undefined)}
            onApplied={() => {
              setWizard(undefined);
              setHistory(wizard.card.code);
            }}
          />
        )}
        {history !== null && (
          <HistoryDrawer key="history" packageCode={history} onClose={() => setHistory(null)} />
        )}
      </AnimatePresence>
    </Panel>
  );
}

function PackageCardView({
  card,
  readOnly,
  onPreview,
  onHistory,
}: {
  card: PackageCard;
  readOnly: boolean;
  onPreview: (version: string) => void;
  onHistory: () => void;
}) {
  const [version, setVersion] = useState(card.version);
  const selectId = useId();
  const contents = card.versions.find((v) => v.version === version)?.contents ?? card.contents;
  return (
    <li className="ipk-card">
      <div className="ipk-card-head">
        <Boxes size={20} aria-hidden="true" />
        <div>
          <h3>{card.name}</h3>
          <p className="adm-muted">
            Codes start with <span className="adm-mono">{card.codePrefix}</span> · latest version{' '}
            {card.version}
          </p>
        </div>
      </div>
      <p className="ipk-description">{card.description}</p>
      {card.disclaimer && (
        <div className="adm-note warning">
          <TriangleAlert size={15} aria-hidden="true" />
          <span>{card.disclaimer}</span>
        </div>
      )}
      <p className="adm-muted">{contentTotal(contents)} template entries in this version.</p>
      <div className="ipk-status">
        {card.lastApplied ? (
          <Tone tone="green">
            Applied {card.lastApplied.package_version} on {dateTime(card.lastApplied.applied_at)}
          </Tone>
        ) : (
          <Tone tone="gray">Not applied yet</Tone>
        )}
        {card.updateAvailable && <Tone tone="blue">Newer version {card.version} available</Tone>}
      </div>
      <div className="ipk-card-actions">
        {card.versions.length > 1 && (
          <label className="ipk-version" htmlFor={selectId}>
            <span>Version</span>
            <select id={selectId} value={version} onChange={(e) => setVersion(e.target.value)}>
              {card.versions.map((v) => (
                <option key={v.version} value={v.version}>
                  {v.version}
                  {v.version === card.version ? ' (latest)' : ''}
                </option>
              ))}
            </select>
          </label>
        )}
        <button className="button primary small" onClick={() => onPreview(version)}>
          <PackagePlus size={14} />
          {readOnly ? 'Preview' : 'Preview and apply'}
        </button>
        {card.lastApplied && (
          <button className="button secondary small" onClick={onHistory}>
            History
          </button>
        )}
      </div>
    </li>
  );
}

export function PreviewDialog({
  card,
  version,
  sections,
  onClose,
  onApplied,
}: {
  card: PackageCard;
  version: string;
  sections: SectionInfo[];
  onClose: () => void;
  onApplied: () => void;
}) {
  const { notify, refresh } = useWorkspace();
  const invalidate = useInvalidateAdmin();
  const contents = card.versions.find((v) => v.version === version)?.contents ?? card.contents;
  const available = sections.filter((s) => contents[s.section]);
  const [selection, setSelection] = useState<Selection>(() => ({
    sections: defaultSections(sections, contents),
    workCenters: {},
    exclude: [],
  }));
  const [status, setStatus] = useState('');
  const [section, setSection] = useState('');
  const [confirming, setConfirming] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const key = useRef(crypto.randomUUID());
  const none = selection.sections.length === 0;
  const preview = useQuery({
    queryKey: [ADMIN, 'industry-preview', card.code, version, selection],
    queryFn: () => request<Preview>(previewPath(card.code, version, selection)),
    enabled: !none,
    placeholderData: keepPreviousData,
  });
  const p = preview.data;
  const entries = useMemo(() => filterEntries(p?.entries ?? [], status, section), [p, status, section]);
  const change = (next: Partial<Selection>) => {
    setSelection((current) => ({ ...current, ...next }));
    setConfirming(false);
    setError('');
    key.current = crypto.randomUUID();
  };
  const sectionLabel = (code: string) => sections.find((s) => s.section === code)?.label ?? code;

  async function apply() {
    setBusy(true);
    setError('');
    try {
      const result = await request<ApplyResult>(
        `${BASE}/${encodeURIComponent(card.code)}/versions/${encodeURIComponent(version)}/apply`,
        applyBody(selection),
        key.current,
      );
      await Promise.all([invalidate(), refresh()]);
      notify(
        `${card.name} ${version} applied: ${result.created} records created` +
          (result.drafts ? `, ${result.drafts} drafts waiting for review.` : '.'),
      );
      onApplied();
    } catch (e) {
      setError((e as Error).message);
      setConfirming(false);
    } finally {
      setBusy(false);
    }
  }

  return (
    <Overlay
      wide
      title={`${card.name} ${version}`}
      subtitle="Preview what this package adds to your workspace. Nothing changes until you apply."
      onClose={() => {
        if (!busy) onClose();
      }}
    >
      <div className="adm-dialog-body ipk-wizard">
        {(p?.disclaimer ?? card.disclaimer) && (
          <div className="adm-note warning">
            <TriangleAlert size={15} aria-hidden="true" />
            <span>{p?.disclaimer ?? card.disclaimer}</span>
          </div>
        )}
        <fieldset className="ipk-fieldset">
          <legend>1. Sections to apply</legend>
          <div className="ipk-sections">
            {available.map((s) => {
              const info = p?.sections.find((x) => x.section === s.section);
              const checked = selection.sections.includes(s.section);
              return (
                <label key={s.section} className="ipk-section">
                  <input
                    type="checkbox"
                    checked={checked}
                    onChange={() =>
                      change({
                        sections: checked
                          ? selection.sections.filter((x) => x !== s.section)
                          : available
                              .map((a) => a.section)
                              .filter((x) => x === s.section || selection.sections.includes(x)),
                      })
                    }
                  />
                  <span>
                    <strong>{s.label}</strong>
                    <span className="adm-muted">
                      {contents[s.section]} {contents[s.section] === 1 ? 'entry' : 'entries'}
                      {info && checked && info.entitled ? ` · ${info.counts.CREATE ?? 0} new` : ''}
                      {info && !info.entitled ? ` · not in your plan (${info.module})` : ''}
                    </span>
                    {s.optIn && (
                      <span className="ipk-optin">
                        Only for a VAT-registered shop: the till then charges VAT on every sale.
                      </span>
                    )}
                  </span>
                </label>
              );
            })}
          </div>
          {none && (
            <p className="form-error" role="alert">
              Choose at least one section.
            </p>
          )}
        </fieldset>

        {p && p.workCenters.length > 0 && (
          <fieldset className="ipk-fieldset">
            <legend>2. Work centers</legend>
            <p className="adm-muted">
              Routings and maintenance plans use these work-center types. Use one of your work centers or let
              the package create a new one.
            </p>
            <div className="ipk-mapping">
              {p.workCenters.map((w) => (
                <label key={w.type} className="ipk-map-row">
                  <span>
                    <strong>{w.name}</strong>
                    <span className="adm-muted"> · {w.kind}</span>
                  </span>
                  <select
                    value={selection.workCenters[w.type] ?? w.mapping}
                    onChange={(e) =>
                      change({ workCenters: { ...selection.workCenters, [w.type]: e.target.value } })
                    }
                  >
                    <option value="NEW">Create new: {w.code}</option>
                    {p.machines.map((m) => (
                      <option key={m.id} value={m.id}>
                        Use {m.code} · {m.name}
                        {m.kind ? ` (${m.kind})` : ''}
                      </option>
                    ))}
                  </select>
                </label>
              ))}
            </div>
          </fieldset>
        )}

        <fieldset className="ipk-fieldset">
          <legend>3. Preview</legend>
          {none ? (
            <p className="adm-muted">Choose sections to see the preview.</p>
          ) : (
            <QueryState
              pending={preview.isPending}
              error={preview.error}
              retry={() => void preview.refetch()}
            >
              {p && (
                <>
                  <p className="ipk-totals" aria-live="polite">
                    {preview.isFetching && <LoaderCircle className="spin" size={13} aria-hidden="true" />}
                    {totalsLine(p.totals)}
                  </p>
                  <div className="ipk-filters" role="group" aria-label="Filter by result">
                    <button
                      type="button"
                      className="adm-chip"
                      aria-pressed={status === ''}
                      onClick={() => setStatus('')}
                    >
                      All ({p.entries.length})
                    </button>
                    {STATUSES.filter((s) => p.totals[s]).map((s) => (
                      <button
                        type="button"
                        key={s}
                        className="adm-chip"
                        aria-pressed={status === s}
                        onClick={() => setStatus(status === s ? '' : s)}
                      >
                        {STATUS_LABEL[s]} ({p.totals[s]})
                      </button>
                    ))}
                    <label className="ipk-version">
                      <span>Section</span>
                      <select value={section} onChange={(e) => setSection(e.target.value)}>
                        <option value="">All sections</option>
                        {available.map((s) => (
                          <option key={s.section} value={s.section}>
                            {s.label}
                          </option>
                        ))}
                      </select>
                    </label>
                  </div>
                  {entries.length === 0 ? (
                    <p className="adm-muted">No entries match this filter.</p>
                  ) : (
                    <ul className="ipk-entries" aria-label="Preview entries">
                      {entries.map((e) => (
                        <li key={e.key} className={`ipk-entry ipk-${e.status.toLowerCase()}`}>
                          <div className="ipk-entry-main">
                            <span className="ipk-entry-title">
                              <span className="adm-mono">{e.code}</span> {e.name !== e.code ? e.name : ''}
                            </span>
                            <span className="adm-muted">
                              {sectionLabel(e.section)}
                              {e.detail ? ` · ${e.detail}` : ''}
                            </span>
                            {e.reason && <span className="ipk-reason">{e.reason}</span>}
                            {e.existing_label && e.status !== 'CONFLICT' && (
                              <span className="adm-muted">Uses {e.existing_label}</span>
                            )}
                          </div>
                          <div className="ipk-entry-side">
                            <Tone tone={STATUS_TONE[e.status]}>{STATUS_LABEL[e.status]}</Tone>
                            {excludable(e.status) && !p.readOnly && (
                              <button
                                type="button"
                                className="button secondary small"
                                aria-label={`${e.status === 'EXCLUDED' ? 'Include' : 'Exclude'} ${e.code}`}
                                onClick={() => change({ exclude: toggleExclude(selection.exclude, e.key) })}
                              >
                                {e.status === 'EXCLUDED' ? 'Include' : 'Exclude'}
                              </button>
                            )}
                          </div>
                        </li>
                      ))}
                    </ul>
                  )}
                  {p.blockers.length > 0 && (
                    <div className="adm-note danger" role="status">
                      <Info size={15} aria-hidden="true" />
                      <ul className="ipk-blockers">
                        {p.blockers.map((b) => (
                          <li key={b}>{b}</li>
                        ))}
                      </ul>
                    </div>
                  )}
                </>
              )}
            </QueryState>
          )}
        </fieldset>

        {confirming && p && (
          <div className="adm-note warning" role="alert">
            <Info size={15} aria-hidden="true" />
            <span>
              Apply {card.name} {version}? {p.totals.CREATE ?? 0} records will be created through the normal
              commands and recorded in the audit trail.{' '}
              {card.shop
                ? 'Sample products can be removed later in one click on Settings → Shop type.'
                : 'BOMs and routings arrive as drafts and are not approved.'}{' '}
              Existing records are not changed. This cannot be undone automatically.
            </span>
          </div>
        )}
        {error && (
          <div className="form-error" role="alert">
            {error}
          </div>
        )}
      </div>
      <div className="dialog-footer">
        <button type="button" className="button secondary" onClick={onClose} disabled={busy}>
          {confirming ? 'Cancel' : 'Close'}
        </button>
        {confirming ? (
          <button
            type="button"
            className="button primary"
            disabled={busy || !p?.canApply}
            onClick={() => void apply()}
          >
            {busy && <LoaderCircle className="spin" size={16} />}
            Confirm and apply
          </button>
        ) : (
          <button
            type="button"
            className="button primary"
            disabled={none || !p?.canApply || preview.isFetching}
            onClick={() => setConfirming(true)}
          >
            Apply {p?.totals.CREATE ? `${p.totals.CREATE} records` : ''}
          </button>
        )}
      </div>
    </Overlay>
  );
}

function HistoryDrawer({ packageCode, onClose }: { packageCode: string; onClose: () => void }) {
  const { query, rows: page } = useAdminPaged('industry-applications', `${BASE}/applications`, {
    package: packageCode || undefined,
    limit: 20,
  });
  const [open, setOpen] = useState<string>();
  const rows = page as unknown as Application[];
  return (
    <Overlay
      drawer
      title="Applied starter packages"
      subtitle="Every apply with who ran it, when, and the records it created."
      onClose={onClose}
    >
      <div className="adm-dialog-body">
        <QueryState pending={query.isPending} error={query.error} retry={() => void query.refetch()}>
          {rows.length === 0 ? (
            <div className="adm-state">No package has been applied yet.</div>
          ) : (
            <ul className="ipk-history" aria-label="Applied packages">
              {rows.map((r) => (
                <li key={r.id}>
                  <button
                    type="button"
                    className="ipk-history-row"
                    aria-expanded={open === r.id}
                    onClick={() => setOpen(open === r.id ? undefined : r.id)}
                  >
                    <span>
                      <strong>
                        {r.number} · {r.package_name} {r.package_version}
                      </strong>
                      <span className="adm-muted">
                        {dateTime(r.applied_at)} by {r.applied_by_name}
                        {r.source === 'PROVISIONING' ? ' (first-run setup)' : ''}
                      </span>
                    </span>
                    <span className="ipk-status">
                      <Tone tone="green">{r.created_count} created</Tone>
                      {r.drafts_waiting > 0 && <Tone tone="amber">{r.drafts_waiting} drafts to review</Tone>}
                    </span>
                  </button>
                  {open === r.id && <ApplicationObjects id={r.id} onNavigate={onClose} />}
                </li>
              ))}
            </ul>
          )}
          <LoadMore query={query} count={rows.length} />
        </QueryState>
      </div>
    </Overlay>
  );
}

function ApplicationObjects({ id, onNavigate }: { id: string; onNavigate: () => void }) {
  const detail = useQuery({
    queryKey: [ADMIN, 'industry-application', id],
    queryFn: () => request<ApplicationDetail>(`${BASE}/applications/${encodeURIComponent(id)}`),
  });
  const d = detail.data;
  return (
    <div className="ipk-objects">
      <QueryState pending={detail.isPending} error={detail.error} retry={() => void detail.refetch()}>
        {d && (
          <>
            <p className="adm-muted">
              Sections: {d.sections.join(', ').toLowerCase().replaceAll('_', ' ')} · {d.skipped_count} skipped
            </p>
            <ul aria-label={`Records created by ${d.number}`}>
              {d.objects.map((o) => (
                <li key={o.seq}>
                  <Link to={objectLink(o.object_kind)} onClick={onNavigate}>
                    <span className="adm-mono">{o.template_code}</span> {o.label}
                  </Link>
                  {o.created_status === 'DRAFT' && (
                    <Tone tone={o.current_status === 'DRAFT' ? 'amber' : 'green'}>
                      {o.current_status === 'DRAFT'
                        ? 'Draft, waiting for review'
                        : `Now ${String(o.current_status ?? 'removed').toLowerCase()}`}
                    </Tone>
                  )}
                </li>
              ))}
            </ul>
          </>
        )}
      </QueryState>
    </div>
  );
}
