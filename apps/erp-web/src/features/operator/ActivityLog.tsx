import { useState } from 'react';
import { ShieldAlert, ShieldCheck } from 'lucide-react';
import { Empty, Panel, Table } from '../../components';
import { humanizeText, fmt } from '../../lib/format';
import { auditLabel } from '../audit/auditLabel';
import { dateTime } from '../inventory/shared';
import { PageFooter, PageState, useCursorPage } from '../lists/cursorPage';
import { operatorApi, operatorKey, operatorRequest } from './api';
import type { AuditVerification } from './api';

const pageSize = 25;

/**
 * The platform activity log (`GET /operator/audit`). With `workspaceId` it shows one client's entries: the API filters
 * by `workspaceId` (MB-0i), and the rows are also filtered here so another client's entry is never listed.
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
              { label: 'Detail', className: 'notes-cell', render: (row) => humanizeText(row.detail) },
            ]}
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

export function verificationText(result: AuditVerification) {
  if (result.valid)
    return `The activity log is intact${result.checked !== undefined ? `: ${fmt(result.checked)} entries checked` : ''}${result.verifiedAt ? ` at ${dateTime(result.verifiedAt)}` : ''}.`;
  const at = result.brokenAt;
  const where = at
    ? ` The first entry that does not match is ${at.seq !== undefined ? `number ${fmt(at.seq)}` : (at.id ?? 'unknown')}${at.createdAt ? `, recorded ${dateTime(at.createdAt)}` : ''}.`
    : '';
  return `The activity log failed verification: an entry was changed or removed.${where} ${result.message ?? 'Report this to DexLanka security before taking any other action.'}`;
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
        <div className={`op-banner ${result.valid ? 'ok' : 'bad'}`} role={result.valid ? 'status' : 'alert'}>
          {result.valid ? (
            <ShieldCheck size={18} aria-hidden="true" />
          ) : (
            <ShieldAlert size={18} aria-hidden="true" />
          )}
          <p>{verificationText(result)}</p>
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
