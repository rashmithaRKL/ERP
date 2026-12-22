import { useState } from 'react';
import { ShieldAlert, ShieldCheck } from 'lucide-react';
import { Empty, Panel, Table } from '../../components';
import { codeLabel, fmt, humanizeText } from '../../lib/format';
import { auditLabel } from '../audit/auditLabel';
import { dateTime } from '../inventory/shared';
import { PageFooter, PageState, useCursorPage } from '../lists/cursorPage';
import { operatorApi, operatorKey, operatorRequest } from './api';
import type { AuditVerification } from './api';

const pageSize = 25;

/**
 * The platform activity log (`GET /operator/audit`). With `workspaceId` it shows one client's entries. The V114 audit
 * route has no workspace filter yet: the parameter is sent for when it does, and each page is filtered here so another
 * client's entry is never listed.
 */
export function ActivityTable({ workspaceId }: { workspaceId?: string }) {
  const paged = useCursorPage(
    [...operatorKey, 'audit'],
    '/operator/audit',
    workspaceId ? { workspaceId } : {},
    pageSize,
    true,
    'cursor',
    operatorRequest,
  );
  const rows = workspaceId ? paged.rows.filter((row) => row.workspaceId === workspaceId) : paged.rows;
  return (
    <>
      <PageState paged={paged}>
        {rows.length ? (
          <Table
            label={workspaceId ? 'Client activity' : 'Platform activity'}
            rows={rows}
            compact
            pageSize={pageSize}
            columns={[
              { label: 'Date and time', render: (row) => dateTime(row.createdAt) },
              { label: 'Operator', key: 'operatorName' },
              { label: 'Action', render: (row) => auditLabel(String(row.action ?? '')) },
              { label: 'Reference', key: 'reference' },
              {
                label: 'Detail',
                className: 'notes-cell',
                render: (row) => {
                  const lines = changeLines((row as unknown as { changes?: unknown }).changes);
                  return (
                    <div className="cell-stack">
                      <span>{humanizeText(row.detail)}</span>
                      {lines.map((line) => (
                        <small key={line}>{line}</small>
                      ))}
                      {row.ip && <small>From {String(row.ip)}</small>}
                    </div>
                  );
                },
              },
            ]}
          />
        ) : workspaceId && paged.hasNext ? (
          <Empty
            title="No entries for this client on this page"
            body="Use the next page to look further back in the platform activity."
          />
        ) : (
          <Empty
            title="No activity"
            body={
              workspaceId
                ? 'Operator actions on this client will appear here.'
                : 'Operator actions will appear here as they are recorded.'
            }
          />
        )}
      </PageState>
      <PageFooter paged={paged} label="events" />
    </>
  );
}

const brokenReason = {
  HASH_MISMATCH: 'the entry was changed after it was recorded',
  LINK_MISMATCH: 'an entry before it was removed, inserted or changed',
  GAP: 'an entry number is missing',
} as const;

export function verificationText(result: AuditVerification) {
  if (result.intact)
    return `The activity log is intact: ${fmt(result.rows)} entries checked at ${dateTime(result.checkedAt)}.`;
  const broken = result.firstBroken;
  const where = broken
    ? ` The first problem is at entry ${fmt(broken.chainNo)}: ${brokenReason[broken.reason] ?? broken.reason}.`
    : '';
  return `The activity log failed verification.${where} Do not change anything else and report this to DexLanka security.`;
}

/** `changes: {before, after}` of an audit row as "field: before → after" lines (MB-0i). */
export function changeLines(changes: unknown): string[] {
  if (!changes || typeof changes !== 'object') return [];
  const { before = {}, after = {} } = changes as {
    before?: Record<string, unknown>;
    after?: Record<string, unknown>;
  };
  const show = (value: unknown) =>
    value === null || value === undefined
      ? '—'
      : Array.isArray(value)
        ? value.join(', ') || '—'
        : typeof value === 'object'
          ? JSON.stringify(value)
          : String(value);
  return [...new Set([...Object.keys(before ?? {}), ...Object.keys(after ?? {})])].map(
    (field) => `${codeLabel(field)}: ${show(before?.[field])} → ${show(after?.[field])}`,
  );
}

export function PlatformActivity() {
  const [checking, setChecking] = useState(false);
  const [result, setResult] = useState<AuditVerification>();
  const [error, setError] = useState('');
  async function verify() {
    setChecking(true);
    setError('');
    setResult(undefined);
    try {
      setResult(await operatorApi.verifyAudit());
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setChecking(false);
    }
  }
  return (
    <Panel
      title="Platform activity"
      subtitle="Every operator action, in a tamper-evident chain."
      action={
        <button className="button secondary" disabled={checking} onClick={() => void verify()}>
          <ShieldCheck size={16} aria-hidden="true" /> {checking ? 'Verifying…' : 'Verify chain'}
        </button>
      }
    >
      {result && (
        <div
          className={`op-banner ${result.intact ? 'ok' : 'bad'}`}
          role={result.intact ? 'status' : 'alert'}
        >
          {result.intact ? (
            <ShieldCheck size={18} aria-hidden="true" />
          ) : (
            <ShieldAlert size={18} aria-hidden="true" />
          )}
          <p>{verificationText(result)}</p>
          {result.head && (
            <p className="op-chain-head">
              Latest entry {fmt(result.head.chainNo)}, hash <code>{result.head.hash}</code>. Keep a copy of
              this hash outside the server: a later rewrite of the whole log would not match it.
            </p>
          )}
        </div>
      )}
      {error && (
        <div className="form-error" role="alert">
          {error}
        </div>
      )}
      <ActivityTable />
    </Panel>
  );
}
