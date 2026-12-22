import { useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { RefreshCw } from 'lucide-react';
import { dateTime, QueryState } from '../inventory/shared';
import { isStaleRevision, operatorApi, operatorKey } from './api';
import type { Plan, WorkspaceDetail, WorkspaceModules } from './api';
import type { ConfirmSpec } from './ConfirmDialog';
import { missingDependencies, missingText, moduleChange, moduleName, orderModules } from './moduleCatalog';
import type { ModuleChange } from './moduleCatalog';
import { ModulePicker } from './ModulePicker';

export const STALE_MESSAGE =
  'Someone else changed this client’s sections after you opened them. Reload to see the current sections, then make your change again.';

/**
 * The client's sections (MB-0h, V113). Ticks are a draft until saved; every save shows what is added and removed,
 * sends the revision it started from and reports 409 STALE_REVISION (changed elsewhere) instead of overwriting.
 * A package can be applied as the client's own set, or the client can return to following its package.
 */
export function ModulesTab({
  workspace,
  plans,
  confirm,
}: {
  workspace: WorkspaceDetail;
  plans: Plan[];
  confirm: (spec: ConfirmSpec<unknown>) => void;
}) {
  const qc = useQueryClient();
  const key = [...operatorKey, 'modules', workspace.id];
  const current = useQuery({ queryKey: key, queryFn: () => operatorApi.modules(workspace.id) });
  return (
    <QueryState pending={current.isPending} error={current.error} retry={() => void current.refetch()}>
      {current.data && (
        <ModulesEditor
          key={current.data.revision}
          workspace={workspace}
          saved={current.data}
          plans={plans.filter((plan) => plan.active)}
          confirm={confirm}
          reload={() => void qc.invalidateQueries({ queryKey: key })}
          onSaved={(next) => {
            qc.setQueryData(key, next);
            void qc.invalidateQueries({ queryKey: [...operatorKey, 'workspaces'] });
            void qc.invalidateQueries({ queryKey: [...operatorKey, 'workspace', workspace.id] });
          }}
        />
      )}
    </QueryState>
  );
}

function ChangeSummary({ name, change }: { name: string; change: ModuleChange }) {
  const names = (codes: string[]) => codes.map((code) => moduleName(code)).join(', ');
  return (
    <div className="op-change">
      <p>Review the change for {name}:</p>
      <dl>
        <div>
          <dt>Added</dt>
          <dd>{change.added.length ? names(change.added) : 'None'}</dd>
        </div>
        <div>
          <dt>Removed</dt>
          <dd>{change.removed.length ? names(change.removed) : 'None'}</dd>
        </div>
        <div>
          <dt>Unchanged</dt>
          <dd>{change.unchanged.length ? names(change.unchanged) : 'None'}</dd>
        </div>
      </dl>
      {change.removed.length > 0 && (
        <p>
          {name}’s users lose the removed sections’ pages at their next request. No record is deleted: turning
          a section on again shows everything as it was.
        </p>
      )}
    </div>
  );
}

function ModulesEditor({
  workspace,
  saved,
  plans,
  confirm,
  reload,
  onSaved,
}: {
  workspace: WorkspaceDetail;
  saved: WorkspaceModules;
  plans: Plan[];
  confirm: (spec: ConfirmSpec<unknown>) => void;
  reload: () => void;
  onSaved: (next: WorkspaceModules) => void;
}) {
  const [draft, setDraft] = useState(() => orderModules(saved.modules));
  const [stale, setStale] = useState(false);
  const change = moduleChange(saved.modules, draft);
  const dirty = change.added.length + change.removed.length > 0;
  const missing = missingDependencies(draft);
  const custom = saved.source === 'CUSTOM';
  const template = plans.find((plan) => plan.code === saved.templateCode);

  async function guard<T>(run: () => Promise<T>) {
    try {
      return await run();
    } catch (e) {
      if (isStaleRevision(e)) {
        setStale(true);
        throw new Error(STALE_MESSAGE);
      }
      throw e;
    }
  }

  function save() {
    confirm({
      title: 'Save sections',
      subject: workspace.name,
      destructive: change.removed.length > 0,
      reason: true,
      confirmLabel: 'Save sections',
      message: <ChangeSummary name={workspace.name} change={change} />,
      run: (reason, requestKey) =>
        guard(() =>
          operatorApi.saveModules(
            workspace.id,
            { modules: draft, expectedRevision: saved.revision, reason },
            requestKey,
          ),
        ),
      onDone: (result) => onSaved(result as WorkspaceModules),
    });
  }

  function applyPackage(plan: Plan) {
    const next = moduleChange(saved.modules, plan.modules);
    confirm({
      title: `Apply ${plan.name}`,
      subject: workspace.name,
      destructive: next.removed.length > 0,
      reason: true,
      confirmLabel: 'Apply package sections',
      message: (
        <>
          <ChangeSummary name={workspace.name} change={next} />
          <p className="muted">
            The client keeps these sections when {plan.name} is edited later. Its package, users and trial do
            not change.
          </p>
        </>
      ),
      run: (reason, requestKey) =>
        guard(() =>
          operatorApi.applyTemplate(
            workspace.id,
            { planCode: plan.code, expectedRevision: saved.revision, reason },
            requestKey,
          ),
        ),
      onDone: (result) => onSaved(result as WorkspaceModules),
    });
  }

  function followPlan() {
    confirm({
      title: 'Follow the package again',
      subject: workspace.name,
      destructive: moduleChange(saved.modules, saved.planModules).removed.length > 0,
      reason: true,
      confirmLabel: 'Follow package',
      message: (
        <>
          <ChangeSummary name={workspace.name} change={moduleChange(saved.modules, saved.planModules)} />
          <p className="muted">
            From now on the client’s sections change whenever {saved.plan.name} changes.
          </p>
        </>
      ),
      run: (reason, requestKey) =>
        guard(() =>
          operatorApi.usePlan(workspace.id, { expectedRevision: saved.revision, reason }, requestKey),
        ),
      onDone: (result) => onSaved(result as WorkspaceModules),
    });
  }

  return (
    <section className="platform-stack" aria-label="Sections">
      <div className="op-section-heading">
        <div>
          <h3>Sections</h3>
          <p className="muted">
            Tick what {workspace.name} can use. Its users see only these sections, with their own data.
          </p>
        </div>
      </div>
      <div className="op-banner" role="note">
        <p>
          {custom
            ? `Own set of sections${template ? ` (from ${template.name})` : ''}. Changes to the ${saved.plan.name} package do not affect it.`
            : `Follows the ${saved.plan.name} package: its sections change when the package changes.`}
          {saved.updatedAt &&
            ` Last changed ${dateTime(saved.updatedAt)}${saved.updatedBy ? ` by ${saved.updatedBy}` : ''}.`}
        </p>
        {custom && (
          <button className="button secondary small" disabled={stale} onClick={followPlan}>
            Follow package again
          </button>
        )}
      </div>
      {stale && (
        <div className="op-banner bad" role="alert">
          <p>{STALE_MESSAGE}</p>
          <button className="button secondary small" onClick={reload}>
            <RefreshCw size={14} aria-hidden="true" /> Reload sections
          </button>
        </div>
      )}
      {plans.length > 0 && (
        <div className="op-templates" role="group" aria-label="Apply a package’s sections">
          <span>Apply a package:</span>
          {plans.map((plan) => (
            <button
              key={plan.code}
              type="button"
              className="button secondary small"
              disabled={stale || dirty}
              title={dirty ? 'Save or undo your ticks first' : undefined}
              onClick={() => applyPackage(plan)}
            >
              {plan.name}
            </button>
          ))}
        </div>
      )}
      <ModulePicker selected={draft} onChange={setDraft} disabled={stale} />
      {missing.length > 0 && (
        <p className="form-error" role="alert">
          {missingText(missing)}.
        </p>
      )}
      <div className="op-save-bar">
        <span className="muted" role="status">
          {dirty ? `${change.added.length} to add, ${change.removed.length} to remove` : 'No unsaved changes'}
        </span>
        <button
          type="button"
          className="button secondary"
          disabled={!dirty}
          onClick={() => setDraft(orderModules(saved.modules))}
        >
          Undo changes
        </button>
        <button
          type="button"
          className="button primary"
          disabled={!dirty || stale || missing.length > 0}
          onClick={save}
        >
          Review and save
        </button>
      </div>
    </section>
  );
}
