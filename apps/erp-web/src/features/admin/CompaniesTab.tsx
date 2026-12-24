import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Building2, Pencil, Plus, UserMinus, UserPlus } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Badge, Empty, Panel, Table } from '../../components';
import type { Row } from '../../lib/api';
import { request, SESSION_CHANGED } from '../../lib/api';
import { text } from '../../lib/format';
import { READ_ONLY_HINT } from '../licensing/licence';
import { ADMIN, ROLE_LABELS, ROLES, useInvalidateAdmin } from './api';
import { QueryState } from './shared';

const ROLE_OPTIONS = ROLES.map((role) => ({ value: role, label: ROLE_LABELS[role] }));

/** The administrator's own memberships changed: reload the session so the company switcher follows. */
function refreshSession() {
  window.dispatchEvent(new Event(SESSION_CHANGED));
}

/**
 * MB-28a Administration → Companies: the legal entities of the workspace and who works in each, with which role.
 * Documents, stock, the ledger, periods, approval policies and tax registration belong to one company; items,
 * partners, sites and the chart of accounts are shared. Administrators manage the companies they administer.
 */
export function CompaniesTab() {
  const { user, data, openForm } = useWorkspace();
  const invalidate = useInvalidateAdmin();
  const readOnly = !!data?.licence?.readOnly;
  const [selected, setSelected] = useState<string>('');
  const companies = useQuery({
    queryKey: [ADMIN, 'companies'],
    queryFn: () => request<{ current: string; items: Row[] }>('/admin/companies'),
  });
  const chosen = selected || text(companies.data?.current);
  const detail = useQuery({
    queryKey: [ADMIN, 'company', chosen],
    queryFn: () =>
      request<Row & { members: Row[]; candidates: Row[] }>(`/admin/companies/${encodeURIComponent(chosen)}`),
    enabled: !!chosen && !!companies.data?.items.find((c) => c.id === chosen && c.manage),
  });

  const createCompany = () =>
    openForm({
      title: 'New company',
      description:
        'A legal entity of this workspace with its own documents, stock, ledger and tax registration.',
      submit: 'Create company',
      fields: [
        {
          name: 'code',
          label: 'Code',
          hint: 'Up to 20 capital letters, digits, - or _ (for example EXPORT)',
        },
        { name: 'name', label: 'Name' },
        { name: 'legalName', label: 'Legal name', optional: true },
      ],
      run: async (values, key) => {
        await request('/admin/companies', { ...values, code: values.code.trim().toUpperCase() }, key);
        await invalidate();
        refreshSession();
      },
    });

  const editCompany = (company: Row) =>
    openForm({
      title: `Edit ${text(company.code)}`,
      submit: 'Save company',
      fields: [
        { name: 'name', label: 'Name', defaultValue: text(company.name) },
        { name: 'legalName', label: 'Legal name', defaultValue: text(company.legal_name), optional: true },
        ...(company.primary_company
          ? []
          : [
              {
                name: 'active',
                label: 'Status',
                defaultValue: company.active ? 'true' : 'false',
                options: [
                  { value: 'true', label: 'Active' },
                  { value: 'false', label: 'Inactive' },
                ],
              },
            ]),
      ],
      run: async (values, key) => {
        await request(
          `/admin/companies/${encodeURIComponent(text(company.id))}`,
          { name: values.name, legalName: values.legalName, active: (values.active ?? 'true') === 'true' },
          key,
        );
        await invalidate();
        refreshSession();
      },
    });

  const grant = (company: Row, candidates: Row[], member?: Row) =>
    openForm({
      title: member ? `Change role in ${text(company.code)}` : `Add a member to ${text(company.code)}`,
      submit: member ? 'Save role' : 'Add member',
      fields: [
        member
          ? {
              name: 'userId',
              label: 'User',
              defaultValue: text(member.user_id),
              options: [{ value: text(member.user_id), label: text(member.name) }],
            }
          : {
              name: 'userId',
              label: 'User',
              options: candidates.map((u) => ({
                value: text(u.id),
                label: `${text(u.name)} (${text(u.email)})`,
              })),
            },
        {
          name: 'role',
          label: 'Role in this company',
          defaultValue: text(member?.role) || 'VIEWER',
          options: ROLE_OPTIONS,
        },
      ],
      run: async (values, key) => {
        await request(`/admin/companies/${encodeURIComponent(text(company.id))}/members`, values, key);
        await invalidate();
        if (values.userId === user.id) refreshSession();
      },
    });

  const remove = (company: Row, member: Row) =>
    openForm({
      title: `Remove ${text(member.name)} from ${text(company.code)}`,
      description: 'The user can no longer switch to this company; a session working in it ends.',
      submit: 'Remove member',
      fields: [],
      run: async (_values, key) => {
        await request(
          `/admin/companies/${encodeURIComponent(text(company.id))}/members/${encodeURIComponent(text(member.user_id))}/remove`,
          {},
          key,
        );
        await invalidate();
        if (member.user_id === user.id) refreshSession();
      },
    });

  const company = detail.data;
  return (
    <>
      <Panel
        title="Companies"
        subtitle="Legal entities of this workspace"
        action={
          <button
            className="button primary small"
            disabled={readOnly}
            title={readOnly ? READ_ONLY_HINT : undefined}
            onClick={createCompany}
          >
            <Plus size={14} /> New company
          </button>
        }
      >
        <QueryState pending={companies.isPending} error={companies.error} retry={() => companies.refetch()}>
          <Table
            rows={companies.data?.items ?? []}
            compact
            columns={[
              {
                label: 'Company',
                render: (c) => (
                  <span className="cell-stack">
                    <strong>
                      {text(c.code)} · {text(c.name)}
                    </strong>
                    <small>{text(c.legal_name) || (c.primary_company ? 'Primary company' : '')}</small>
                  </span>
                ),
              },
              { label: 'Status', render: (c) => <Badge value={c.active ? 'Active' : 'Inactive'} /> },
              { label: 'Members', key: 'members' },
              { label: 'Your role', render: (c) => (c.my_role ? ROLE_LABELS[text(c.my_role)] : '—') },
              {
                label: '',
                render: (c) =>
                  c.manage ? (
                    <span className="adm-actions">
                      <button className="button secondary small" onClick={() => setSelected(text(c.id))}>
                        <Building2 size={13} /> Members
                      </button>
                      <button
                        className="button secondary small"
                        aria-label={`Edit company ${text(c.code)}`}
                        disabled={readOnly}
                        title={readOnly ? READ_ONLY_HINT : undefined}
                        onClick={() => editCompany(c)}
                      >
                        <Pencil size={13} /> Edit
                      </button>
                    </span>
                  ) : (
                    <span className="muted">Not an administrator here</span>
                  ),
              },
            ]}
          />
        </QueryState>
      </Panel>
      {company && (
        <Panel
          title={`Members of ${text(company.code)}`}
          subtitle="Each member works in this company with the role given here; the role in a user's home company is set under Users while working in that company."
          action={
            <button
              className="button secondary small"
              disabled={readOnly || !company.candidates.length}
              title={readOnly ? READ_ONLY_HINT : undefined}
              onClick={() => grant(company, company.candidates)}
            >
              <UserPlus size={14} /> Add member
            </button>
          }
        >
          {company.members.length ? (
            <Table
              rows={company.members}
              compact
              columns={[
                {
                  label: 'User',
                  render: (m) => (
                    <span className="cell-stack">
                      <strong>{text(m.name)}</strong>
                      <small>{text(m.email)}</small>
                    </span>
                  ),
                },
                { label: 'Role', render: (m) => ROLE_LABELS[text(m.role)] ?? text(m.role) },
                { label: 'Home company', render: (m) => (m.home ? 'Yes' : '—') },
                {
                  label: '',
                  render: (m) =>
                    m.home ? (
                      <span className="muted">Role set under Users</span>
                    ) : (
                      <span className="adm-actions">
                        <button
                          className="button secondary small"
                          disabled={readOnly}
                          onClick={() => grant(company, company.candidates, m)}
                        >
                          <Pencil size={13} /> Role
                        </button>
                        <button
                          className="button secondary small"
                          aria-label={`Remove ${text(m.name)}`}
                          disabled={readOnly}
                          onClick={() => remove(company, m)}
                        >
                          <UserMinus size={13} /> Remove
                        </button>
                      </span>
                    ),
                },
              ]}
            />
          ) : (
            <Empty title="No members" body="Add the people who work in this company." />
          )}
        </Panel>
      )}
    </>
  );
}
