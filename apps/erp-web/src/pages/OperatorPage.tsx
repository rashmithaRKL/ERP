import type { StarterPackage } from '../features/operator/api';
import { useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { AnimatePresence } from 'motion/react';
import { KeyRound, LogOut, Moon, Plus, ShieldCheck, Sun } from 'lucide-react';
import { useTabParam } from '../app/urlState';
import { Badge, Empty, FormDialog, Panel, Table } from '../components';
import type { FormSpec } from '../components';
import { ChangePasswordDialog } from '../features/admin/ChangePasswordDialog';
import { auditLabel } from '../features/audit/auditLabel';
import { useLocale } from '../features/i18n/LocaleProvider';
import { formatLocaleDate } from '../features/i18n/locale';
import { dateTime, QueryState } from '../features/inventory/shared';
import { PageFooter, PageState, useCursorPage } from '../features/lists/cursorPage';
import { operatorKey, provisionForm } from '../features/operator/api';
import type { AdminActivation, Plan } from '../features/operator/api';
import { PlanDialog } from '../features/operator/PlanDialog';
import { ActivationLink } from '../features/operator/ActivationLink';
import { WorkspaceDrawer } from '../features/operator/WorkspaceDrawer';
import { moduleLabel } from '../features/subscription/modules';
import { seatsLabel } from '../features/subscription/subscription';
import { request, token } from '../lib/api';
import type { OperatorUser } from '../lib/api';
import { endBrowserSession } from '../lib/browserStorage';
import { fmt, humanizeText, num, text } from '../lib/format';
import { Tabs } from '../motion/motion';

const tabs = [
  { value: 'workspaces', label: 'Workspaces' },
  { value: 'plans', label: 'Plans' },
  { value: 'audit', label: 'Platform audit' },
];
const pageSize = 25;

export default function OperatorPage({
  user,
  dark,
  toggleTheme,
  switchDemoPersona,
}: {
  user: OperatorUser;
  dark: boolean;
  toggleTheme: () => void;
  switchDemoPersona: (persona: string) => Promise<void>;
}) {
  const qc = useQueryClient();
  const { t } = useLocale();
  const [tab, setTab] = useTabParam(
    tabs.map((item) => item.value),
    'workspaces',
  );
  const [workspaceId, setWorkspaceId] = useState<string>();
  const [plan, setPlan] = useState<Plan | null>();
  const [editPassword, setEditPassword] = useState(false);
  const [form, setForm] = useState<FormSpec>();
  const [access, setAccess] = useState<AdminActivation>();
  const [notice, setNotice] = useState('');
  const [accountPending, setAccountPending] = useState(false);
  const [accountError, setAccountError] = useState('');
  const plans = useQuery({
    queryKey: [...operatorKey, 'plans'],
    queryFn: () => request<Plan[]>('/operator/plans'),
    enabled: tab !== 'audit',
  });
  const packages = useQuery({
    queryKey: [...operatorKey, 'industry-packages'],
    queryFn: () => request<StarterPackage[]>('/operator/industry-packages'),
    enabled: tab === 'workspaces',
  });
  const availablePlans = plans.data ?? [];
  const refresh = () => void qc.invalidateQueries({ queryKey: operatorKey });

  async function accountCommand(run: () => Promise<void>) {
    setAccountPending(true);
    setAccountError('');
    try {
      await run();
    } catch (e) {
      setAccountError((e as Error).message);
    } finally {
      setAccountPending(false);
    }
  }
  async function signOut() {
    await request('/auth/logout', {});
    endBrowserSession(user);
    await token();
    window.location.replace('/');
  }

  return (
    <div className="platform-shell">
      <a className="skip-link" href="#platform-main">
        {t('shell.skipToContent')}
      </a>
      <header className="platform-header">
        <div className="platform-identity">
          <div className="brand">
            <span>Dex</span>Lanka
          </div>
          <span>
            <ShieldCheck size={16} aria-hidden="true" /> Platform operator
          </span>
        </div>
        <div className="platform-actions">
          <button
            className="icon-button"
            aria-label={t(dark ? 'shell.useLightTheme' : 'shell.useDarkTheme')}
            onClick={toggleTheme}
          >
            {dark ? <Sun size={18} /> : <Moon size={18} />}
          </button>
          <button className="button secondary small" onClick={() => setEditPassword(true)}>
            <KeyRound size={15} aria-hidden="true" /> Change password
          </button>
          <button
            className="button secondary small"
            disabled={accountPending}
            onClick={() => void accountCommand(signOut)}
          >
            <LogOut size={15} aria-hidden="true" /> Sign out
          </button>
        </div>
      </header>
      <main id="platform-main" className="platform-main" tabIndex={-1}>
        <div className="page-heading">
          <div>
            <h1>Platform operator console</h1>
            <p>Signed in as {user.email}</p>
          </div>
        </div>
        {user.tenant.demo && (
          <div className="demo-ribbon platform-demo-ribbon">
            <strong>Demo console</strong>
            <div className="platform-actions">
              <button
                disabled={accountPending}
                onClick={() => void accountCommand(() => switchDemoPersona('admin'))}
              >
                Main demo workspace
              </button>
              <button
                disabled={accountPending}
                onClick={() => void accountCommand(() => switchDemoPersona('trial'))}
              >
                Trial workspace
              </button>
            </div>
          </div>
        )}
        {accountError && (
          <div className="form-error" role="alert">
            {accountError}
          </div>
        )}
        {notice && (
          <p className="platform-notice" role="status">
            {notice}
          </p>
        )}
        <div className="panel admin-tabbar">
          <Tabs
            label="Platform console sections"
            items={tabs}
            value={tab}
            onChange={(next) => {
              setNotice('');
              setTab(next);
            }}
          />
        </div>
        {tab === 'workspaces' && (
          <Workspaces
            onOpen={setWorkspaceId}
            onProvision={() => setForm(provisionForm(availablePlans, packages.data ?? [], setAccess))}
            canProvision={packages.isSuccess && availablePlans.some((item) => item.active)}
            plansError={plans.error || packages.error}
            retryPlans={() => void Promise.all([plans.refetch(), packages.refetch()])}
          />
        )}
        {tab === 'plans' && (
          <Panel
            title="Subscription plans"
            action={
              <button
                className="button primary"
                disabled={plans.isPending || plans.isError}
                onClick={() => setPlan(null)}
              >
                <Plus size={16} /> New plan
              </button>
            }
          >
            <QueryState pending={plans.isPending} error={plans.error} retry={() => void plans.refetch()}>
              {availablePlans.length ? (
                <Table
                  label="Subscription plans"
                  rows={availablePlans.map(({ modules, ...item }) => ({
                    ...item,
                    id: item.code,
                    included: modules.map(moduleLabel).join(', '),
                  }))}
                  columns={[
                    {
                      label: 'Plan',
                      render: (row) => (
                        <div className="cell-stack">
                          <strong>{text(row.name)}</strong>
                          <small>
                            {row.id}
                            {row.system ? ' · System plan' : ''}
                          </small>
                        </div>
                      ),
                    },
                    {
                      label: 'Status',
                      render: (row) => <Badge value={row.active ? 'ACTIVE' : 'INACTIVE'} />,
                    },
                    { label: 'Optional modules', key: 'included', className: 'notes-cell' },
                    {
                      label: 'Seats',
                      render: (row) => seatsLabel(null, row.seatLimit === null ? null : num(row.seatLimit)),
                    },
                    {
                      label: 'Trial',
                      render: (row) => (row.trialDays === null ? 'No trial' : `${fmt(row.trialDays)} days`),
                    },
                    {
                      label: 'Actions',
                      render: (row) =>
                        !row.system && (
                          <button
                            className="button secondary small"
                            aria-label={`Edit ${text(row.name)}`}
                            onClick={() => setPlan(availablePlans.find((item) => item.code === row.id))}
                          >
                            Edit
                          </button>
                        ),
                    },
                  ]}
                />
              ) : (
                <Empty title="No plans" body="Create a subscription plan to provision workspaces." />
              )}
            </QueryState>
          </Panel>
        )}
        {tab === 'audit' && <PlatformAudit />}
      </main>
      <AnimatePresence>
        {workspaceId && (
          <WorkspaceDrawer
            key={workspaceId}
            id={workspaceId}
            plans={availablePlans}
            openForm={setForm}
            issued={setAccess}
            onClose={() => setWorkspaceId(undefined)}
          />
        )}
        {form && (
          <FormDialog
            key="operator-command"
            spec={form}
            onClose={() => setForm(undefined)}
            onSuccess={() => {
              setNotice('Workspace updated successfully.');
              refresh();
            }}
          />
        )}
        {access && (
          <ActivationLink key="administrator-access" access={access} onClose={() => setAccess(undefined)} />
        )}
        {plan !== undefined && (
          <PlanDialog
            key="plan"
            plan={plan ?? undefined}
            existingCodes={availablePlans.map((item) => item.code)}
            onClose={() => setPlan(undefined)}
            onSuccess={() => {
              setNotice('Plan saved successfully.');
              refresh();
            }}
          />
        )}
        {editPassword && (
          <ChangePasswordDialog
            key="operator-password"
            email={user.email}
            onClose={() => setEditPassword(false)}
            onChanged={() => {
              setEditPassword(false);
              setNotice('Password changed successfully.');
            }}
          />
        )}
      </AnimatePresence>
    </div>
  );
}

function Workspaces({
  onOpen,
  onProvision,
  canProvision,
  plansError,
  retryPlans,
}: {
  onOpen: (id: string) => void;
  onProvision: () => void;
  canProvision: boolean;
  plansError: Error | null;
  retryPlans: () => void;
}) {
  const { locale } = useLocale();
  const paged = useCursorPage(
    [...operatorKey, 'workspaces'],
    '/operator/workspaces',
    {},
    pageSize,
    true,
    'cursor',
  );
  return (
    <Panel
      title="Workspaces"
      action={
        <button className="button primary" disabled={!canProvision} onClick={onProvision}>
          <Plus size={16} aria-hidden="true" /> Provision workspace
        </button>
      }
    >
      {plansError && (
        <div className="form-error server-error" role="alert">
          {plansError.message}
          <button className="button secondary small" onClick={retryPlans}>
            Retry plans
          </button>
        </div>
      )}
      <PageState paged={paged}>
        {paged.rows.length ? (
          <Table
            label="Workspaces"
            rows={paged.rows}
            compact
            pageSize={pageSize}
            onRow={(row) => onOpen(row.id)}
            columns={[
              { label: 'Organization', key: 'name' },
              { label: 'Status', render: (row) => <Badge value={row.status} /> },
              { label: 'Plan', key: 'planName' },
              {
                label: 'Seats',
                render: (row) =>
                  seatsLabel(num(row.seatsUsed), row.seatLimit === null ? null : num(row.seatLimit)),
              },
              { label: 'Created', render: (row) => formatLocaleDate(locale, text(row.createdAt)) },
            ]}
          />
        ) : (
          <Empty title="No workspaces" body="Provision a workspace to get started." />
        )}
      </PageState>
      <PageFooter paged={paged} label="workspaces" />
    </Panel>
  );
}

function PlatformAudit() {
  const paged = useCursorPage([...operatorKey, 'audit'], '/operator/audit', {}, pageSize, true, 'cursor');
  return (
    <Panel title="Platform audit">
      <PageState paged={paged}>
        {paged.rows.length ? (
          <Table
            label="Platform audit"
            rows={paged.rows}
            compact
            pageSize={pageSize}
            columns={[
              { label: 'Date and time', render: (row) => dateTime(row.createdAt) },
              { label: 'Operator', key: 'operatorName' },
              { label: 'Action', render: (row) => auditLabel(text(row.action)) },
              { label: 'Reference', key: 'reference' },
              { label: 'Detail', className: 'notes-cell', render: (row) => humanizeText(row.detail) },
            ]}
          />
        ) : (
          <Empty
            title="No platform activity"
            body="Operator actions will appear here as they are recorded."
          />
        )}
      </PageState>
      <PageFooter paged={paged} label="events" />
    </Panel>
  );
}
