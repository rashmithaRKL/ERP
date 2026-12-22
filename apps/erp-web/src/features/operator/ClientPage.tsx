import { useQuery, useQueryClient } from '@tanstack/react-query';
import { ArrowLeft } from 'lucide-react';
import { Badge, Empty, Panel, Table } from '../../components';
import type { FormSpec } from '../../components';
import { text } from '../../lib/format';
import { Tabs } from '../../motion/motion';
import { useUrlParams } from '../../app/urlState';
import { BrandingForm } from '../branding/BrandingForm';
import type { WorkspaceAppearance } from '../branding/branding';
import { useLocale } from '../i18n/LocaleProvider';
import { formatLocaleDate } from '../i18n/locale';
import { dateTime, QueryState } from '../inventory/shared';
import { seatsLabel } from '../subscription/subscription';
import { ActivityTable } from './ActivityLog';
import { AdminsTab } from './AdminsTab';
import { operatorApi, operatorKey, operatorRequest, planChangeForm, workspacePath } from './api';
import type { AdminActivation, ModuleTemplate, Plan, WorkspaceDetail } from './api';
import type { ConfirmSpec } from './ConfirmDialog';
import { ModuleChips } from './ModulePicker';
import { ModulesTab } from './ModulesTab';

const sections = [
  { value: 'overview', label: 'Overview' },
  { value: 'modules', label: 'Sections' },
  { value: 'admins', label: 'Admins' },
  { value: 'branding', label: 'Branding' },
  { value: 'activity', label: 'Activity' },
];

/** One client: overview and status, sections, administrator sign-ins, branding and its activity. */
export function ClientPage({
  id,
  plans,
  templates,
  onBack,
  openForm,
  confirm,
  issued,
  notify,
}: {
  id: string;
  plans: Plan[];
  templates: ModuleTemplate[];
  onBack: () => void;
  openForm: (form: FormSpec) => void;
  confirm: (spec: ConfirmSpec<unknown>) => void;
  issued: (access: AdminActivation) => void;
  notify: (message: string) => void;
}) {
  const [params, update] = useUrlParams();
  const raw = params.get('section') ?? '';
  const section = sections.some((item) => item.value === raw) ? raw : 'overview';
  const detail = useQuery({
    queryKey: [...operatorKey, 'workspace', id],
    queryFn: () => operatorApi.workspace(id),
  });
  const workspace = detail.data;
  return (
    <div className="platform-stack">
      <div className="op-client-heading">
        <button className="button secondary small" onClick={onBack}>
          <ArrowLeft size={15} aria-hidden="true" /> All clients
        </button>
        {workspace && (
          <div className="op-client-title">
            <h2>{workspace.name}</h2>
            <Badge value={workspace.status} />
            <span className="muted">{workspace.planName}</span>
          </div>
        )}
      </div>
      <QueryState pending={detail.isPending} error={detail.error} retry={() => void detail.refetch()}>
        {workspace && (
          <Panel className="op-client-panel">
            <Tabs
              label={`${workspace.name} sections`}
              items={sections}
              value={section}
              onChange={(next) => update({ section: next === 'overview' ? null : next })}
            />
            <div
              className="op-client-body"
              role="tabpanel"
              aria-label={sections.find((s) => s.value === section)?.label}
            >
              {section === 'overview' && (
                <Overview
                  workspace={workspace}
                  plans={plans}
                  openForm={openForm}
                  confirm={confirm}
                  notify={notify}
                />
              )}
              {section === 'modules' && (
                <ModulesTab workspace={workspace} plans={plans} templates={templates} confirm={confirm} />
              )}
              {section === 'admins' && (
                <AdminsTab workspace={workspace} confirm={confirm} openForm={openForm} issued={issued} />
              )}
              {section === 'branding' && <Branding id={workspace.id} />}
              {section === 'activity' && <ActivityTable workspaceId={workspace.id} />}
            </div>
          </Panel>
        )}
      </QueryState>
    </div>
  );
}

function Overview({
  workspace,
  plans,
  openForm,
  confirm,
  notify,
}: {
  workspace: WorkspaceDetail;
  plans: Plan[];
  openForm: (form: FormSpec) => void;
  confirm: (spec: ConfirmSpec<unknown>) => void;
  notify: (message: string) => void;
}) {
  const { locale } = useLocale();
  const qc = useQueryClient();
  const suspended = workspace.status === 'SUSPENDED';
  const plan = plans.find((item) => item.code === workspace.planCode);
  function changeStatus() {
    confirm({
      title: suspended ? 'Reactivate client' : 'Suspend client',
      subject: workspace.name,
      destructive: !suspended,
      reason: true,
      confirmLabel: suspended ? 'Reactivate client' : 'Suspend client',
      message: suspended
        ? `${workspace.name}’s users can sign in again.`
        : `Every user of ${workspace.name}, administrators included, is signed out now and cannot sign in until you reactivate the client. Their data is kept.`,
      run: (reason, key) =>
        operatorRequest(
          `${workspacePath(workspace.id)}/${suspended ? 'reactivate' : 'suspend'}`,
          { reason },
          key,
        ),
      onDone: () => {
        notify(suspended ? `${workspace.name} reactivated.` : `${workspace.name} suspended.`);
        void qc.invalidateQueries({ queryKey: [...operatorKey] });
      },
    });
  }
  return (
    <div className="platform-stack">
      <dl className="platform-facts">
        <div>
          <dt>Status</dt>
          <dd>
            <Badge value={workspace.status} />
          </dd>
        </div>
        <div>
          <dt>Package</dt>
          <dd>{workspace.planName}</dd>
        </div>
        <div>
          <dt>Users</dt>
          <dd>{seatsLabel(workspace.seatsUsed, workspace.seatLimit)}</dd>
        </div>
        <div>
          <dt>Trial ends</dt>
          <dd>{workspace.trialEndsOn ? formatLocaleDate(locale, workspace.trialEndsOn) : 'No trial'}</dd>
        </div>
        <div>
          <dt>Last activity</dt>
          <dd>
            {workspace.lastActivityAt === undefined
              ? '—'
              : workspace.lastActivityAt
                ? dateTime(workspace.lastActivityAt)
                : 'No sign-in yet'}
          </dd>
        </div>
        <div>
          <dt>Created</dt>
          <dd>{formatLocaleDate(locale, workspace.createdAt)}</dd>
        </div>
        <div>
          <dt>Currency</dt>
          <dd>{workspace.currency}</dd>
        </div>
        <div>
          <dt>Tax regime</dt>
          <dd>{workspace.taxRegime}</dd>
        </div>
      </dl>
      <div className="platform-stack">
        <h3>Sections</h3>
        <ModuleChips codes={workspace.modules ?? plan?.modules ?? []} />
      </div>
      <div className="op-actions-row">
        <button className={`button ${suspended ? 'primary' : 'danger-ghost'}`} onClick={changeStatus}>
          {suspended ? 'Reactivate client' : 'Suspend client'}
        </button>
        <button
          className="button secondary"
          disabled={!plans.some((item) => item.active)}
          onClick={() => openForm(planChangeForm(workspace, plans))}
        >
          Change package
        </button>
      </div>
      <section className="platform-stack" aria-label="Package history">
        <h3>Package history</h3>
        {workspace.history.length ? (
          <Table
            label="Package history"
            rows={workspace.history}
            pageSize={8}
            columns={[
              {
                label: 'Package',
                render: (row) => (
                  <div className="cell-stack">
                    <strong>{text(row.planName)}</strong>
                    {row.current && <small>Current package</small>}
                  </div>
                ),
              },
              { label: 'Effective from', render: (row) => formatLocaleDate(locale, text(row.effectiveFrom)) },
              { label: 'Trial ends', render: (row) => formatLocaleDate(locale, text(row.trialEndsOn)) },
              { label: 'Changed by', key: 'operatorName' },
              { label: 'Reason', className: 'notes-cell', key: 'reason' },
            ]}
          />
        ) : (
          <Empty title="No package history" body="Package assignments will appear here." />
        )}
      </section>
    </div>
  );
}

function Branding({ id }: { id: string }) {
  const path = `${workspacePath(id)}/branding`;
  const branding = useQuery({
    queryKey: [...operatorKey, 'branding', id],
    queryFn: () => operatorRequest<WorkspaceAppearance>(path),
  });
  return (
    <section className="platform-stack" aria-label="Branding">
      <h3>Branding</h3>
      <p className="muted">The client’s accent colour and logo, shown to its users.</p>
      <QueryState pending={branding.isPending} error={branding.error} retry={() => void branding.refetch()}>
        {branding.data && (
          <BrandingForm
            appearance={branding.data}
            endpoint={path}
            onSaved={() => branding.refetch()}
            send={operatorRequest}
          />
        )}
      </QueryState>
    </section>
  );
}
