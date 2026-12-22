import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { AnimatePresence } from 'motion/react';
import { LoaderCircle, UserPlus } from 'lucide-react';
import { Badge, Empty, Overlay, Table } from '../../components';
import type { Row } from '../../lib/api';
import type { RequestError } from '../../lib/api';
import { newRequestKey } from '../../lib/idempotency';
import { dateTime, QueryState } from '../inventory/shared';
import { seatsLabel } from '../subscription/subscription';
import { adminStatus, availableActions } from './adminActions';
import { activationLinkForm, operatorApi, operatorKey } from './api';
import type { AdminActivation, ClientAdmin, WorkspaceDetail } from './api';
import type { FormSpec } from '../../components';
import type { ConfirmSpec } from './ConfirmDialog';

/**
 * The client's administrator sign-ins (MB-0i): add, disable or enable, reset password or two-step sign-in, unlock and
 * resend activation. Every command is confirmed with the client's and the administrator's names and an audited reason.
 */
export function AdminsTab({
  workspace,
  confirm,
  openForm,
  issued,
}: {
  workspace: WorkspaceDetail;
  confirm: (spec: ConfirmSpec<unknown>) => void;
  openForm: (form: FormSpec) => void;
  issued: (access: AdminActivation) => void;
}) {
  const qc = useQueryClient();
  const key = [...operatorKey, 'admins', workspace.id];
  const admins = useQuery({ queryKey: key, queryFn: () => operatorApi.admins(workspace.id), retry: false });
  const [adding, setAdding] = useState(false);
  const refresh = () => void qc.invalidateQueries({ queryKey: [...operatorKey] });
  const unsupported = (admins.error as RequestError | null)?.status === 404;

  if (unsupported) return <FirstAdminOnly workspace={workspace} openForm={openForm} issued={issued} />;

  function act(admin: ClientAdmin, action: ReturnType<typeof availableActions>[number]) {
    const who = `${admin.name} (${admin.email})`;
    confirm({
      title: action.title,
      subject: `${workspace.name} · ${admin.name}`,
      message: action.message(workspace.name, who),
      confirmLabel: action.confirm,
      destructive: action.destructive,
      reason: true,
      run: (reason, requestKey) =>
        operatorApi.adminAction(workspace.id, admin.id, action.code, reason, requestKey),
      onDone: (result) => {
        refresh();
        const answer = result as { activation?: AdminActivation['activation'] } | undefined;
        if (answer && 'activation' in answer)
          issued({ adminEmail: admin.email, activation: answer.activation ?? null });
      },
    });
  }

  return (
    <section className="platform-stack" aria-label="Administrators">
      <div className="op-section-heading">
        <div>
          <h3>Administrators</h3>
          <p className="muted">
            People who manage {workspace.name}’s own users and settings.
            {admins.data && ` Users: ${seatsLabel(admins.data.seatsUsed, admins.data.seatLimit)}.`}
          </p>
        </div>
        <button className="button primary small" onClick={() => setAdding(true)}>
          <UserPlus size={15} aria-hidden="true" /> Add administrator
        </button>
      </div>
      <QueryState pending={admins.isPending} error={admins.error} retry={() => void admins.refetch()}>
        {admins.data?.rows.length ? (
          <Table
            label={`${workspace.name} administrators`}
            rows={admins.data.rows.map((admin) => admin as unknown as Row)}
            compact
            pageSize={20}
            columns={[
              {
                label: 'Administrator',
                key: 'name',
                render: (row) => (
                  <div className="cell-stack">
                    <strong>{String(row.name)}</strong>
                    <small>{String(row.email)}</small>
                  </div>
                ),
              },
              {
                label: 'Status',
                render: (row) => {
                  const admin = row as unknown as ClientAdmin;
                  return (
                    <div className="cell-stack">
                      <Badge value={adminStatus(admin)} />
                      <small>
                        {admin.mfaEnabled ? 'Two-step on' : 'Two-step off'}
                        {admin.firstAdmin ? ' · First administrator' : ''}
                        {admin.locked && admin.lockedUntil
                          ? ` · Locked until ${dateTime(admin.lockedUntil)}`
                          : ''}
                        {admin.activationExpiresAt
                          ? ` · Link expires ${dateTime(admin.activationExpiresAt)}`
                          : ''}
                      </small>
                    </div>
                  );
                },
              },
              {
                label: 'Last sign-in',
                render: (row) => (row.lastSignInAt ? dateTime(row.lastSignInAt) : 'Never'),
              },
              {
                label: 'Actions',
                render: (row) => {
                  const admin = row as unknown as ClientAdmin;
                  return (
                    <div className="op-row-actions">
                      {availableActions(admin).map((action) => (
                        <button
                          key={action.code}
                          type="button"
                          className={`button small ${action.destructive ? 'danger-ghost' : 'secondary'}`}
                          aria-label={`${action.label}: ${admin.name}`}
                          onClick={(event) => {
                            event.stopPropagation();
                            act(admin, action);
                          }}
                        >
                          {action.label}
                        </button>
                      ))}
                    </div>
                  );
                },
              },
            ]}
          />
        ) : (
          <Empty title="No administrators" body="Add an administrator so the client can sign in." />
        )}
      </QueryState>
      <AnimatePresence>
        {adding && (
          <AddAdminDialog
            key="add-admin"
            workspace={workspace}
            onClose={() => setAdding(false)}
            onAdded={(access) => {
              refresh();
              issued(access);
            }}
          />
        )}
      </AnimatePresence>
    </section>
  );
}

/** Before MB-0i only the first administrator is known; keep the V97 activation-link command available. */
function FirstAdminOnly({
  workspace,
  openForm,
  issued,
}: {
  workspace: WorkspaceDetail;
  openForm: (form: FormSpec) => void;
  issued: (access: AdminActivation) => void;
}) {
  const admin = workspace.firstAdmin;
  return (
    <section className="platform-stack" aria-label="First administrator">
      <h3>First administrator</h3>
      {admin ? (
        <div className="platform-admin">
          <div className="cell-stack">
            <strong>{admin.name}</strong>
            <small>{admin.email}</small>
          </div>
          {admin.canResendPassword && (
            <button
              className="button secondary small"
              onClick={() => openForm(activationLinkForm(workspace, issued))}
            >
              Issue new activation link
            </button>
          )}
        </div>
      ) : (
        <p className="muted">No first administrator is recorded for this client.</p>
      )}
      <p className="muted">Managing every administrator sign-in needs the updated platform API.</p>
    </section>
  );
}

function AddAdminDialog({
  workspace,
  onClose,
  onAdded,
}: {
  workspace: WorkspaceDetail;
  onClose: () => void;
  onAdded: (access: AdminActivation) => void;
}) {
  const key = useRef(newRequestKey());
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const values = new FormData(event.currentTarget);
    setPending(true);
    setError('');
    try {
      const result = await operatorApi.addAdmin(
        workspace.id,
        {
          name: String(values.get('name')).trim(),
          email: String(values.get('email')).trim(),
          reason: String(values.get('reason')).trim(),
        },
        key.current,
      );
      onClose();
      onAdded({ adminEmail: result.email, activation: result.activation ?? null });
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setPending(false);
    }
  }
  return (
    <Overlay
      title="Add administrator"
      subtitle={`${workspace.name}: they receive a one-time activation link to choose their own password.`}
      onClose={() => !pending && onClose()}
    >
      <form onSubmit={(event) => void submit(event)}>
        <div className="form-fields">
          <label className="field">
            <span>Name</span>
            <input name="name" required maxLength={160} autoComplete="off" />
          </label>
          <label className="field">
            <span>Email</span>
            <input name="email" type="email" required maxLength={254} autoComplete="off" />
          </label>
          <label className="field">
            <span>Reason</span>
            <textarea name="reason" required minLength={5} maxLength={400} />
            <em>Recorded in the activity log. Enter 5–400 characters.</em>
          </label>
          {error && (
            <div className="form-error" role="alert">
              {error}
            </div>
          )}
        </div>
        <div className="dialog-footer">
          <button type="button" className="button secondary" disabled={pending} onClick={onClose}>
            Cancel
          </button>
          <button className="button primary" disabled={pending}>
            {pending && <LoaderCircle size={16} className="spin" />}
            Add administrator
          </button>
        </div>
      </form>
    </Overlay>
  );
}
