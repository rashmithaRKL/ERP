import { useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { KeyRound, Plus } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Badge, Panel, selectField, Table } from '../../components';
import type { Row } from '../../lib/api';
import { request } from '../../lib/api';
import { fmt, text } from '../../lib/format';
import { Tabs } from '../../motion/motion';
import {
  dateTime,
  PASSWORD_MIN,
  ROLE_LABELS,
  ROLES,
  useAdminPaged,
  useDebounced,
  useInvalidateAdmin,
} from './api';
import { LoadMore, QueryState, SearchBox, Tone, UserStatus } from './shared';
import { useLicenceUsage } from '../licensing/api';
import { atUserLimit, READ_ONLY_HINT, usageLabel } from '../licensing/licence';
import { InvitationsPanel } from './InvitationsPanel';
import { SiteAccessDialog } from './SiteAccessDialog';
import { UserDialog } from './UserDialog';

const STATUSES = [
  { value: 'all', label: 'All' },
  { value: 'ACTIVE', label: 'Active' },
  { value: 'INACTIVE', label: 'Inactive' },
];

/** Server-paged user directory with search, role and status filters; a row opens the user dialog. */
export function UsersTab() {
  const { openForm, notify, user: me, data } = useWorkspace();
  // V36: licence usage ("7 of 10 users"); a new account beyond the licence's limit would be refused.
  const licence = useLicenceUsage();
  const users = licence.data?.users;
  const full = !!users && atUserLimit(users.active, users.max, users.enforced);
  const readOnly = !!data?.licence?.readOnly;
  const invalidate = useInvalidateAdmin();
  const [status, setStatus] = useState('all');
  const [role, setRole] = useState('');
  const [search, setSearch] = useState('');
  const [open, setOpen] = useState<Row>();
  const [scopeUser, setScopeUser] = useState<Row>();
  const q = useDebounced(search);
  const { query, rows, summary } = useAdminPaged('users', '/admin/users', {
    q,
    role,
    status: status === 'all' ? undefined : status,
    limit: 50,
  });
  function addUser() {
    openForm({
      title: 'Add team member',
      description: `They sign in with this initial password once and must choose their own (${PASSWORD_MIN}+ characters) before they can work. Share it through your approved secure channel.`,
      submit: 'Create account',
      fields: [
        { name: 'name', label: 'Full name' },
        { name: 'email', label: 'Work email', type: 'email' },
        {
          name: 'password',
          label: `Initial password (${PASSWORD_MIN}+ characters)`,
          type: 'password',
          hint: 'Stored only as a bcrypt hash.',
        },
        selectField(
          'role',
          'Role',
          ROLES.map((r) => ({ value: r, label: ROLE_LABELS[r] })),
        ),
      ],
      run: async (values, key) => {
        await request('/users', values, key);
        await invalidate();
      },
    });
  }
  return (
    <Panel
      title="Users"
      subtitle="Sign-in access, roles and password state for everyone in this workspace."
      className="admin-users"
      action={
        <div className="adm-actions">
          {users && (
            <span className="adm-chip" title="Active named accounts under the licence">
              <strong>{usageLabel(users.active, users.max)}</strong>
            </span>
          )}
          <button
            className="button primary small"
            onClick={addUser}
            disabled={full || readOnly}
            title={
              readOnly
                ? READ_ONLY_HINT
                : full
                  ? 'The licence user limit is reached: deactivate a user or install a licence with more users.'
                  : undefined
            }
          >
            <Plus size={14} />
            Add team member
          </button>
        </div>
      }
    >
      <div className="adm-toolbar">
        <div className="adm-filters">
          <SearchBox value={search} onChange={setSearch} placeholder="Search name or email…" />
          <select aria-label="Role" value={role} onChange={(e) => setRole(e.target.value)}>
            <option value="">Any role</option>
            {ROLES.map((r) => (
              <option key={r} value={r}>
                {ROLE_LABELS[r]}
              </option>
            ))}
          </select>
        </div>
        {summary && (
          <div className="adm-actions">
            <span className="adm-chip">
              <strong>{fmt(summary.active)}</strong> active
            </span>
            <span className="adm-chip">
              <strong>{fmt(summary.admins)}</strong> administrators
            </span>
            {!!summary.pending_password && (
              <span className="adm-chip">
                <KeyRound size={12} />
                <strong>{fmt(summary.pending_password)}</strong> password change pending
              </span>
            )}
          </div>
        )}
      </div>
      <Tabs compact label="User status" items={STATUSES} value={status} onChange={setStatus} />
      <QueryState pending={query.isPending} error={query.error} retry={() => query.refetch()}>
        <Table
          rows={rows}
          compact
          pageSize={Math.max(rows.length, 1)}
          onRow={(r) => setOpen(r)}
          columns={[
            {
              label: 'User',
              render: (r) => (
                <div className="cell-stack">
                  <strong>
                    {text(r.name)}
                    {r.id === me.id ? ' (you)' : ''}
                  </strong>
                  <span>{text(r.email)}</span>
                </div>
              ),
            },
            { label: 'Role', render: (r) => <Badge value={ROLE_LABELS[text(r.role)] ?? r.role} /> },
            { label: 'Status', render: (r) => <UserStatus user={r} /> },
            {
              label: 'Site access',
              render: (r) =>
                r.role === 'ADMIN' ? (
                  <span className="muted">Unrestricted</span>
                ) : (
                  <button
                    className="button secondary small"
                    aria-label={`Manage site access for ${text(r.name)}`}
                    onClick={(e) => {
                      e.stopPropagation();
                      setScopeUser(r);
                    }}
                  >
                    Manage access
                  </button>
                ),
            },
            {
              label: 'Two-step',
              render: (r) =>
                r.mfa_enabled ? (
                  <Tone tone="green">On</Tone>
                ) : r.role === 'ADMIN' && me.mfaRequired ? (
                  <Tone tone="amber">Required</Tone>
                ) : (
                  <span className="muted">Off</span>
                ),
            },
            {
              label: 'Last sign-in',
              render: (r) =>
                r.last_login_at ? dateTime(r.last_login_at) : <span className="muted">Never</span>,
            },
          ]}
        />
        <LoadMore query={query} count={rows.length} />
      </QueryState>
      <InvitationsPanel readOnly={readOnly || full} />
      <AnimatePresence>
        {scopeUser && (
          <SiteAccessDialog
            key={`scope-${scopeUser.id}`}
            user={scopeUser}
            readOnly={readOnly}
            onClose={() => setScopeUser(undefined)}
            onSaved={() => {
              setScopeUser(undefined);
              notify('Site access saved successfully.');
            }}
          />
        )}
        {open && (
          <UserDialog
            key={open.id}
            user={open}
            onClose={() => setOpen(undefined)}
            onChanged={(next) => {
              setOpen(next);
              void invalidate();
            }}
          />
        )}
      </AnimatePresence>
    </Panel>
  );
}
