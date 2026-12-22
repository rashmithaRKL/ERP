import { useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { RefreshCw } from 'lucide-react';
import type { RequestError } from '../../lib/api';
import { dateTime, QueryState } from '../inventory/shared';
import { isStaleRevision, operatorApi, operatorKey } from './api';
import type { ModuleTemplate, Plan, WorkspaceDetail, WorkspaceModules } from './api';
import type { ConfirmSpec } from './ConfirmDialog';
import { missingDependencies, missingText, moduleChange, moduleName, orderModules } from './moduleCatalog';
import { ModuleChips, ModulePicker } from './ModulePicker';

export const STALE_MESSAGE =
  'Someone else changed this client’s sections after you opened them. Reload to see the current sections, then make your change again.';

/**
 * The client's sections (MB-0h). Ticks are a draft until saved; the save shows what is added and removed, sends the
 * revision it started from and reports a 409 (changed elsewhere) instead of overwriting.
 */
export function ModulesTab({
  workspace,
  plans,
  templates,
  confirm,
}: {
  workspace: WorkspaceDetail;
  plans: Plan[];
  templates: ModuleTemplate[];
  confirm: (spec: ConfirmSpec<unknown>) => void;
}) {
  const qc = useQueryClient();
  const key = [...operatorKey, 'modules', workspace.id];
  const current = useQuery({ queryKey: key, queryFn: () => operatorApi.modules(workspace.id), retry: false });
  const unsupported = (current.error as RequestError | null)?.status === 404;
  if (unsupported) {
    const plan = plans.find((item) => item.code === workspace.planCode);
    return (
      <section className="platform-stack" aria-label="Sections">
        <h3>Sections</h3>
        <p>
          {workspace.name} uses the sections of the <strong>{workspace.planName}</strong> package:
        </p>
        <ModuleChips codes={workspace.modules ?? plan?.modules ?? []} />
        <p className="muted">Choosing sections per client needs the updated platform API.</p>
      </section>
    );
  }
  return (
    <QueryState pending={current.isPending} error={current.error} retry={() => void current.refetch()}>
      {current.data && (
        <ModulesEditor
          key={current.data.revision}
          workspace={workspace}
          saved={current.data}
          quick={templates.length ? templates : plans.filter((plan) => plan.active)}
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

function ModulesEditor({
  workspace,
  saved,
  quick,
  confirm,
  reload,
  onSaved,
}: {
  workspace: WorkspaceDetail;
  saved: WorkspaceModules;
  quick: { code: string; name: string; modules: string[] }[];
  confirm: (spec: ConfirmSpec<unknown>) => void;
  reload: () => void;
  onSaved: (next: WorkspaceModules) => void;
}) {
  const [draft, setDraft] = useState(() => orderModules(saved.modules));
  const [stale, setStale] = useState(false);
  const change = moduleChange(saved.modules, draft);
  const dirty = change.added.length + change.removed.length > 0;
  const missing = missingDependencies(draft);

  function save() {
    const names = (codes: string[]) => codes.map((code) => moduleName(code)).join(', ');
    confirm({
      title: 'Save sections',
      subject: workspace.name,
      destructive: change.removed.length > 0,
      reason: true,
      confirmLabel: 'Save sections',
      message: (
        <div className="op-change">
          <p>Review the change for {workspace.name}:</p>
          <dl>
            {change.added.length > 0 && (
              <div>
                <dt>Added</dt>
                <dd>{names(change.added)}</dd>
              </div>
            )}
            {change.removed.length > 0 && (
              <div>
                <dt>Removed</dt>
                <dd>{names(change.removed)}</dd>
              </div>
            )}
            <div>
              <dt>Unchanged</dt>
              <dd>{change.unchanged.length ? names(change.unchanged) : 'None'}</dd>
            </div>
          </dl>
          {change.removed.length > 0 && (
            <p>
              Users of {workspace.name} lose the removed sections’ pages at their next request. Records
              already entered are not deleted.
            </p>
          )}
        </div>
      ),
      run: async (reason, requestKey) => {
        try {
          return await operatorApi.saveModules(
            workspace.id,
            { modules: draft, revision: saved.revision, reason },
            requestKey,
          );
        } catch (e) {
          if (isStaleRevision(e)) {
            setStale(true);
            throw new Error(STALE_MESSAGE);
          }
          throw e;
        }
      },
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
            {saved.updatedAt &&
              ` Last changed ${dateTime(saved.updatedAt)}${saved.updatedBy ? ` by ${saved.updatedBy}` : ''}.`}
          </p>
        </div>
      </div>
      {stale && (
        <div className="op-banner bad" role="alert">
          <p>{STALE_MESSAGE}</p>
          <button className="button secondary small" onClick={reload}>
            <RefreshCw size={14} aria-hidden="true" /> Reload sections
          </button>
        </div>
      )}
      {quick.length > 0 && (
        <div className="op-templates" role="group" aria-label="Quick apply a package">
          <span>Quick apply:</span>
          {quick.map((item) => (
            <button
              key={item.code}
              type="button"
              className="button secondary small"
              disabled={stale}
              onClick={() => setDraft(orderModules(item.modules))}
            >
              {item.name}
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
