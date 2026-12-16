import { useQuery } from '@tanstack/react-query';
import { Badge, Empty, Overlay, Table } from '../../components';
import type { FormSpec } from '../../components';
import { request } from '../../lib/api';
import { text } from '../../lib/format';
import { BrandingForm } from '../branding/BrandingForm';
import type { WorkspaceAppearance } from '../branding/branding';
import { useLocale } from '../i18n/LocaleProvider';
import { formatLocaleDate } from '../i18n/locale';
import { QueryState } from '../inventory/shared';
import { seatsLabel } from '../subscription/subscription';
import { activationLinkForm, operatorKey, planChangeForm, statusForm, workspacePath } from './api';
import type { AdminActivation, Plan, WorkspaceDetail } from './api';

export function WorkspaceDrawer({
  id,
  plans,
  openForm,
  issued,
  onClose,
}: {
  id: string;
  plans: Plan[];
  openForm: (form: FormSpec) => void;
  issued: (access: AdminActivation) => void;
  onClose: () => void;
}) {
  const { locale } = useLocale();
  const detail = useQuery({
    queryKey: [...operatorKey, 'workspace', id],
    queryFn: () => request<WorkspaceDetail>(workspacePath(id)),
  });
  const brandingPath = `${workspacePath(id)}/branding`;
  const branding = useQuery({
    queryKey: [...operatorKey, 'branding', id],
    queryFn: () => request<WorkspaceAppearance>(brandingPath),
    enabled: detail.isSuccess,
  });
  const workspace = detail.data;
  const admin = workspace?.firstAdmin;
  return (
    <Overlay
      title={workspace?.name ?? 'Workspace'}
      subtitle="Subscription and access"
      onClose={onClose}
      drawer
      wide
    >
      <QueryState pending={detail.isPending} error={detail.error} retry={() => void detail.refetch()}>
        {workspace && (
          <>
            <div className="drawer-body platform-stack">
              <dl className="platform-facts">
                <div>
                  <dt>Status</dt>
                  <dd>
                    <Badge value={workspace.status} />
                  </dd>
                </div>
                <div>
                  <dt>Current plan</dt>
                  <dd>{workspace.planName}</dd>
                </div>
                <div>
                  <dt>Seats</dt>
                  <dd>{seatsLabel(workspace.seatsUsed, workspace.seatLimit)}</dd>
                </div>
                <div>
                  <dt>Trial ends</dt>
                  <dd>
                    {workspace.trialEndsOn ? formatLocaleDate(locale, workspace.trialEndsOn) : 'No trial'}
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
                  <p className="muted">No first administrator is recorded for this workspace.</p>
                )}
              </section>
              <section className="platform-stack" aria-label="Workspace appearance">
                <h3>Workspace appearance</h3>
                <QueryState
                  pending={branding.isPending}
                  error={branding.error}
                  retry={() => void branding.refetch()}
                >
                  {branding.data && (
                    <BrandingForm
                      appearance={branding.data}
                      endpoint={brandingPath}
                      onSaved={() => branding.refetch()}
                    />
                  )}
                </QueryState>
              </section>
              <section className="platform-stack" aria-label="Subscription history">
                <h3>Subscription history</h3>
                {workspace.history.length ? (
                  <Table
                    label="Subscription history"
                    rows={workspace.history}
                    pageSize={8}
                    columns={[
                      {
                        label: 'Plan',
                        render: (row) => (
                          <div className="cell-stack">
                            <strong>{text(row.planName)}</strong>
                            {row.current && <small>Current plan</small>}
                          </div>
                        ),
                      },
                      {
                        label: 'Effective from',
                        render: (row) => formatLocaleDate(locale, text(row.effectiveFrom)),
                      },
                      {
                        label: 'Trial ends',
                        render: (row) => formatLocaleDate(locale, text(row.trialEndsOn)),
                      },
                      { label: 'Changed by', key: 'operatorName' },
                      { label: 'Reason', className: 'notes-cell', key: 'reason' },
                    ]}
                  />
                ) : (
                  <Empty title="No subscription history" body="Plan assignments will appear here." />
                )}
              </section>
            </div>
            <div className="dialog-footer platform-actions">
              <button className="button secondary" onClick={() => openForm(statusForm(workspace))}>
                {workspace.status === 'SUSPENDED' ? 'Reactivate workspace' : 'Suspend workspace'}
              </button>
              <button
                className="button primary"
                disabled={!plans.some((plan) => plan.active)}
                onClick={() => openForm(planChangeForm(workspace, plans))}
              >
                Change plan
              </button>
            </div>
          </>
        )}
      </QueryState>
    </Overlay>
  );
}
