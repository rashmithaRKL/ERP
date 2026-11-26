import { useRef, useState } from 'react';
import type { DragEvent } from 'react';
import {
  CircleCheck,
  Clock3,
  Copy,
  Download,
  FileKey2,
  FileUp,
  KeyRound,
  LoaderCircle,
  Lock,
  RefreshCw,
  ShieldAlert,
  ShieldCheck,
  TriangleAlert,
  Users,
} from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Panel, Progress, Table } from '../../components';
import type { RequestError } from '../../lib/api';
import { fmt, text } from '../../lib/format';
import { dateTime } from '../admin/api';
import { QueryState, Tone } from '../admin/shared';
import { installLicence, licenceRequest, requestOnlineCheck, useLicence, useLicenceRefresh } from './api';
import type { InstallResult, LicenceDetail } from './api';
import {
  atUserLimit,
  checkLicenceFile,
  daysText,
  licenceDate,
  stateLabel,
  stateTone,
  usageLabel,
} from './licence';

const ONLINE_RESULTS: Record<string, string> = {
  OK: 'Confirmed',
  RENEWED: 'Renewed',
  REVOKED: 'Revoked',
  UNREACHABLE: 'Server not reachable (no effect)',
  REJECTED: 'Answer rejected (no effect)',
};

/** Administration → Licence (ADMIN): state, usage, upload/replace, licence request details and history. */
export function LicenceTab() {
  const query = useLicence();
  return (
    <div className="admin-section licence-section">
      <QueryState pending={query.isPending} error={query.error} retry={() => query.refetch()}>
        {query.data && <LicenceDetails detail={query.data} />}
      </QueryState>
    </div>
  );
}

function LicenceDetails({ detail }: { detail: LicenceDetail }) {
  const l = detail.licence;
  const tone = stateTone(detail.state);
  const readOnlyTone = detail.readOnly
    ? 'danger'
    : tone === 'amber'
      ? 'warning'
      : tone === 'green'
        ? 'success'
        : '';
  const usage = detail.users;
  const limit = atUserLimit(usage.active, usage.max, usage.enforced);
  return (
    <>
      <Panel
        title="Licence"
        subtitle="Signed per-site licence of this installation. Licensing never deletes, hides or encrypts data."
        action={<Tone tone={tone}>{stateLabel(detail.state)}</Tone>}
      >
        <div className="licence-body">
          <div className={`adm-note ${readOnlyTone}`} role={detail.readOnly ? 'alert' : undefined}>
            {detail.readOnly ? (
              <Lock size={16} />
            ) : tone === 'green' ? (
              <ShieldCheck size={16} />
            ) : (
              <ShieldAlert size={16} />
            )}
            <span>{detail.message}</span>
          </div>
          {detail.problem && (
            <div className="adm-note danger">
              <TriangleAlert size={16} />
              <span>
                <strong>The installed licence is not valid</strong> ({detail.problem.code}):{' '}
                {detail.problem.message}
              </span>
            </div>
          )}
          {detail.clock.behind && (
            <div className="adm-note warning">
              <Clock3 size={16} />
              <span>
                <strong>The system clock is behind the latest trusted time</strong> (by about{' '}
                {fmt(Math.round(detail.clock.behindMinutes / 60))} hours; trusted time{' '}
                {dateTime(detail.clock.trustedTime)}). Licence dates are evaluated with the trusted time; set
                the server’s date and time correctly.
              </span>
            </div>
          )}
          {!detail.enforced && (
            <div className="adm-note">
              <ShieldCheck size={16} />
              <span>
                Licence enforcement is off on this server (demonstration setting): nothing is ever blocked and
                no user limit applies. Production installations enforce the licence.
              </span>
            </div>
          )}

          <div className="licence-figures">
            <div>
              <span>Licensee</span>
              <strong>{l ? l.licensee : '—'}</strong>
            </div>
            <div>
              <span>Site</span>
              <strong>{l ? text(l.siteName) || l.siteId : '—'}</strong>
            </div>
            <div>
              <span>{detail.state === 'GRACE' ? 'Read-only from' : 'Expires'}</span>
              <strong>
                {detail.state === 'GRACE'
                  ? licenceDate(detail.graceEndsAt)
                  : l
                    ? licenceDate(detail.endsAt)
                    : detail.state === 'EVALUATION'
                      ? `Evaluation until ${licenceDate(detail.evaluationEndsAt)}`
                      : '—'}
              </strong>
            </div>
            <div>
              <span>{detail.state === 'GRACE' ? 'Grace left' : 'Days left'}</span>
              <strong>
                {detail.state === 'GRACE'
                  ? daysText(detail.graceDaysLeft)
                  : detail.state === 'VALID'
                    ? daysText(detail.daysLeft)
                    : detail.state === 'EVALUATION'
                      ? daysText(detail.evaluationDaysLeft)
                      : '—'}
              </strong>
            </div>
          </div>

          <div className="licence-usage">
            <div>
              <Users size={15} />
              <strong>{usageLabel(usage.active, usage.max)}</strong>
              {limit && <Tone tone="amber">Limit reached</Tone>}
            </div>
            {usage.max ? <Progress value={(usage.active / usage.max) * 100} /> : null}
            <small>
              {usage.max
                ? usage.enforced
                  ? 'Active named accounts. New or reactivated accounts beyond the limit are refused; existing users are never locked out and you can always deactivate users.'
                  : 'Active named accounts. The limit is not enforced on this server.'
                : 'Active named accounts. No user limit applies until a licence is installed.'}
            </small>
          </div>

          {l && (
            <dl className="licence-dl">
              <dt>Licence ID</dt>
              <dd className="adm-mono">{l.licenceId}</dd>
              <dt>Edition</dt>
              <dd>{l.edition}</dd>
              <dt>Valid from</dt>
              <dd>{licenceDate(l.validFrom)}</dd>
              <dt>Expires</dt>
              <dd>{licenceDate(l.expiresAt)}</dd>
              <dt>Grace period</dt>
              <dd>
                {l.graceDays} days{detail.graceEndsAt ? ` (until ${licenceDate(detail.graceEndsAt)})` : ''}
              </dd>
              {detail.revocationReason && (
                <>
                  <dt>Revoked</dt>
                  <dd>{detail.revocationReason}</dd>
                </>
              )}
              <dt>Bound to</dt>
              <dd>
                Site {l.siteId}
                {l.tenantId ? ' · this company' : ''}
                {l.installationId ? ' · this installation' : ''}
              </dd>
              <dt>Installed</dt>
              <dd>
                {dateTime(l.installedAt)} by {l.installedBy}
                {l.source === 'ONLINE' ? ' (online renewal)' : ''}
              </dd>
              <dt>Signing key</dt>
              <dd className="adm-mono">{l.keyId}</dd>
            </dl>
          )}
          <OnlineCheck detail={detail} />
        </div>
      </Panel>
      <UploadPanel hasLicence={!!l} />
      <RequestPanel detail={detail} />
      {detail.history.length > 0 && (
        <Panel
          title="Licence history"
          subtitle="Every installed licence is kept; replaced licences stay as history."
        >
          <Table
            rows={detail.history}
            compact
            label="Licence history"
            columns={[
              { label: 'Licence', render: (r) => <span className="adm-mono">{text(r.licence_id)}</span> },
              { label: 'Users', render: (r) => fmt(r.max_active_users) },
              { label: 'Valid until', render: (r) => licenceDate(text(r.expires_at)) },
              {
                label: 'Installed',
                render: (r) => `${dateTime(r.installed_at)} · ${text(r.installed_by_name)}`,
              },
              {
                label: 'Source',
                render: (r) => (r.source === 'ONLINE' ? 'Online renewal' : 'Uploaded file'),
              },
              {
                label: 'Status',
                render: (r) =>
                  r.status === 'CURRENT' ? (
                    <Tone tone="green">Current</Tone>
                  ) : (
                    <Tone tone="gray">Replaced</Tone>
                  ),
              },
            ]}
          />
        </Panel>
      )}
    </>
  );
}

function OnlineCheck({ detail }: { detail: LicenceDetail }) {
  const { notify } = useWorkspace();
  const refresh = useLicenceRefresh();
  const [busy, setBusy] = useState(false);
  const o = detail.online;
  if (!o.configured)
    return (
      <p className="adm-muted licence-online">
        Online validation: not configured for this licence. It is validated offline only.
      </p>
    );
  async function check() {
    setBusy(true);
    try {
      await requestOnlineCheck();
      notify('Online licence check started; the result appears here shortly.');
      setTimeout(() => void refresh(), 4000);
    } catch (e) {
      notify((e as Error).message);
    } finally {
      setBusy(false);
    }
  }
  return (
    <div className="licence-online">
      <div>
        <strong>Online validation</strong>
        <span>
          {o.lastCheckAt
            ? `Last check ${dateTime(o.lastCheckAt)}: ${ONLINE_RESULTS[text(o.lastResult)] ?? text(o.lastResult)}`
            : 'Not checked yet'}
          {o.lastMessage ? ` · ${o.lastMessage}` : ''}
          {o.nextCheckAt ? ` · next ${dateTime(o.nextCheckAt)}` : ''}
          {!o.enabled ? ' · switched off on this server' : ''}
        </span>
        <small>
          Sends only the licence ID, installation ID, application version and active user count. Works
          offline: an unreachable licence server never affects the workspace.
        </small>
      </div>
      <button className="button secondary small" disabled={busy || !o.enabled} onClick={check}>
        {busy ? <LoaderCircle className="spin" size={13} /> : <RefreshCw size={13} />}
        Check now
      </button>
    </div>
  );
}

function UploadPanel({ hasLicence }: { hasLicence: boolean }) {
  const { notify } = useWorkspace();
  const refresh = useLicenceRefresh();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<{ message: string; code?: string }>();
  const [done, setDone] = useState<InstallResult>();
  const [over, setOver] = useState(false);
  const input = useRef<HTMLInputElement>(null);

  async function choose(file: File | undefined) {
    if (!file) return;
    setError(undefined);
    setDone(undefined);
    const problem = checkLicenceFile(file.name, file.size);
    if (problem) {
      setError({ message: problem });
      return;
    }
    setBusy(true);
    try {
      const content = await file.text();
      const result = await installLicence(file.name, content, crypto.randomUUID());
      setDone(result);
      notify(
        result.alreadyInstalled
          ? 'This licence is already installed.'
          : `Licence ${result.licenceId} installed successfully.`,
      );
      await refresh();
    } catch (e) {
      const err = e as RequestError;
      setError({ message: err.message, code: err.code });
    } finally {
      setBusy(false);
      if (input.current) input.current.value = '';
    }
  }

  function drop(e: DragEvent<HTMLLabelElement>) {
    e.preventDefault();
    setOver(false);
    void choose(e.dataTransfer.files?.[0]);
  }

  return (
    <Panel
      title={hasLicence ? 'Replace licence' : 'Install licence'}
      subtitle="The file is checked before anything changes: signature, company, site, installation and dates. Allowed even while the workspace is read-only."
    >
      <div className="adm-import-body">
        <label
          className={`adm-drop ${over ? 'over' : ''}`}
          onDragOver={(e) => {
            e.preventDefault();
            setOver(true);
          }}
          onDragLeave={() => setOver(false)}
          onDrop={drop}
        >
          <input
            ref={input}
            type="file"
            accept=".json,.lic,.licence,.license,application/json"
            disabled={busy}
            onChange={(e) => void choose(e.target.files?.[0])}
          />
          {busy ? <LoaderCircle className="spin" size={22} /> : <FileUp size={22} />}
          <strong>Choose the licence file or drop it here</strong>
          <span>The .json file you received from DexLanka · up to 64 KB</span>
        </label>
        {error && (
          <div className="form-error" role="alert">
            {error.message}
            {error.code && <code className="licence-code">{error.code}</code>}
          </div>
        )}
        {done && (
          <div className="adm-note success" role="status">
            <CircleCheck size={16} />
            <span>
              {done.alreadyInstalled ? (
                <>This licence is already installed.</>
              ) : (
                <>
                  <strong>{done.licenceId}</strong>{' '}
                  {done.replaced ? 'replaced the previous licence' : 'installed'}: {done.licensee},{' '}
                  {fmt(done.maxActiveUsers)} users, valid until {licenceDate(done.expiresAt)}.
                </>
              )}
            </span>
          </div>
        )}
      </div>
    </Panel>
  );
}

function RequestPanel({ detail }: { detail: LicenceDetail }) {
  const { notify } = useWorkspace();
  const i = detail.installation;
  const request = licenceRequest(detail);
  const textForm = [
    `Company: ${i.company} (${i.tenantId})`,
    ...i.sites.map((s) => `Site: ${text(s.name)} (${text(s.id)})`),
    `Installation ID: ${i.installationId}`,
    `Active users: ${i.activeUsers}`,
  ].join('\n');
  async function copy() {
    try {
      await navigator.clipboard.writeText(textForm);
      notify('Licence request details copied successfully.');
    } catch {
      notify('Copy is not available here; select the details and copy them by hand.');
    }
  }
  function download() {
    const blob = new Blob([JSON.stringify(request, null, 2) + '\n'], { type: 'application/json' });
    const href = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = href;
    a.download = 'dexlanka-licence-request.json';
    a.click();
    setTimeout(() => URL.revokeObjectURL(href), 1000);
    notify('Licence request downloaded.');
  }
  return (
    <Panel
      title="Licence request details"
      subtitle="Send these to DexLanka to receive a licence for this site and installation. They contain no business data."
      action={
        <div className="adm-actions">
          <button className="button secondary small" onClick={copy}>
            <Copy size={13} />
            Copy
          </button>
          <button className="button secondary small" onClick={download}>
            <Download size={13} />
            Download
          </button>
        </div>
      }
    >
      <dl className="licence-dl licence-request">
        <dt>Company</dt>
        <dd>
          {i.company} <span className="adm-mono">({i.tenantId})</span>
        </dd>
        {i.sites.map((s) => (
          <FragmentRow key={text(s.id)} label="Site" value={text(s.name)} code={text(s.id)} />
        ))}
        <dt>Installation ID</dt>
        <dd className="adm-mono">{i.installationId}</dd>
        <dt>Active users</dt>
        <dd>{fmt(i.activeUsers)}</dd>
        <dt>Trusted signing keys</dt>
        <dd>
          <KeyRound size={12} /> {i.vendorKeys} DexLanka {i.vendorKeys === 1 ? 'key' : 'keys'}
          {i.devKeysTrusted ? ' · development keys trusted (not for production)' : ''}
        </dd>
      </dl>
      {i.vendorKeys === 0 && !i.devKeysTrusted && (
        <div className="licence-body">
          <div className="adm-note warning">
            <FileKey2 size={16} />
            <span>
              This build contains no DexLanka signing key yet, so no licence file can be verified. Install a
              release that includes the vendor key.
            </span>
          </div>
        </div>
      )}
    </Panel>
  );
}

function FragmentRow({ label, value, code }: { label: string; value: string; code: string }) {
  return (
    <>
      <dt>{label}</dt>
      <dd>
        {value} <span className="adm-mono">({code})</span>
      </dd>
    </>
  );
}
