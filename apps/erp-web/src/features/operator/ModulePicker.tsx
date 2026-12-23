import { useId, useState } from 'react';
import { Lock } from 'lucide-react';
import {
  catalog,
  dependencyHint,
  groupModules,
  moduleName,
  neededBy,
  toggleModule,
  withRequirements,
} from './moduleCatalog';
import type { CatalogModule } from './moduleCatalog';

/**
 * The client's sections as grouped checkboxes. Core modules are always on. Ticking a module also ticks what it needs
 * (announced), and a module another ticked module needs cannot be unticked (its checkbox says which one).
 */
export function ModulePicker({
  selected,
  onChange,
  disabled = false,
  legend = 'Sections this client can use',
  list = catalog,
}: {
  selected: string[];
  onChange: (next: string[]) => void;
  disabled?: boolean;
  legend?: string;
  list?: CatalogModule[];
}) {
  const id = useId();
  const [announcement, setAnnouncement] = useState('');
  function toggle(code: string, on: boolean) {
    const next = toggleModule(selected, code, on, list);
    const added = on ? withRequirements(code, list).filter((m) => m !== code && !selected.includes(m)) : [];
    setAnnouncement(
      added.length
        ? `${added.map((m) => moduleName(m, list)).join(', ')} also ticked: ${moduleName(code, list)} needs ${added.length > 1 ? 'them' : 'it'}.`
        : '',
    );
    onChange(next);
  }
  return (
    <fieldset className="op-modules" disabled={disabled}>
      <legend>{legend}</legend>
      {groupModules(list).map(({ group, modules }, index) => (
        <div className="op-module-group" key={group} role="group" aria-labelledby={`${id}-group-${index}`}>
          <h4 id={`${id}-group-${index}`}>{group}</h4>
          <ul>
            {modules.map((module) => {
              const on = module.core || selected.includes(module.code);
              const blockers = module.core ? [] : neededBy(module.code, selected, list);
              const hint = dependencyHint(module.code, list);
              const hintId = `${id}-${module.code}-hint`;
              const locked = module.core || (on && blockers.length > 0);
              return (
                <li key={module.code} className={on ? 'on' : ''}>
                  <label>
                    <input
                      type="checkbox"
                      checked={on}
                      disabled={locked}
                      aria-describedby={hint || blockers.length || module.core ? hintId : undefined}
                      onChange={(event) => toggle(module.code, event.currentTarget.checked)}
                    />
                    <span className="op-module-name">
                      <strong>{module.label}</strong>
                      <small>{module.description}</small>
                    </span>
                  </label>
                  {(hint || blockers.length > 0 || module.core) && (
                    <p id={hintId} className="op-module-hint">
                      {module.core ? (
                        <>
                          <Lock size={12} aria-hidden="true" /> Included for every client
                        </>
                      ) : (
                        <>
                          {hint}
                          {hint && blockers.length > 0 ? '. ' : ''}
                          {blockers.length > 0 &&
                            `Needed by ${blockers.map((m) => moduleName(m, list)).join(', ')}: untick ${blockers.length > 1 ? 'those' : 'it'} first`}
                        </>
                      )}
                    </p>
                  )}
                </li>
              );
            })}
          </ul>
        </div>
      ))}
      <p className="sr-only" role="status" aria-live="polite">
        {announcement}
      </p>
      {announcement && (
        <p className="op-module-note" aria-hidden="true">
          {announcement}
        </p>
      )}
    </fieldset>
  );
}

/** Module chips for lists: optional modules by name, core left out. */
export function ModuleChips({ codes, list = catalog }: { codes: string[]; list?: CatalogModule[] }) {
  const core = new Set(list.filter((m) => m.core).map((m) => m.code));
  const shown = codes.filter((code) => !core.has(code));
  if (!shown.length) return <span className="muted">Base only</span>;
  return (
    <ul className="op-chips" aria-label="Sections">
      {shown.map((code) => (
        <li key={code}>{moduleName(code, list)}</li>
      ))}
    </ul>
  );
}

/** Whether the client follows its package (`PLAN`) or has its own set (`CUSTOM`), as text. */
export function ModulesSource({ source }: { source: 'PLAN' | 'CUSTOM' }) {
  return (
    <small className="muted">{source === 'CUSTOM' ? 'Own set of sections' : 'Follows its package'}</small>
  );
}
