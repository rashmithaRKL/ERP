import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { LoaderCircle } from 'lucide-react';
import { Overlay } from '../../components';
import { operatorRequest } from './api';
import type { Plan } from './api';
import { missingDependencies, missingText, orderModules } from './moduleCatalog';
import { ModulePicker } from './ModulePicker';

export function PlanDialog({
  plan,
  existingCodes,
  onClose,
  onSuccess,
}: {
  plan?: Plan;
  existingCodes: string[];
  onClose: () => void;
  onSuccess: () => void;
}) {
  const key = useRef(crypto.randomUUID());
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  const [modules, setModules] = useState(() => orderModules(plan?.modules ?? []));
  const missing = missingDependencies(modules);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const values = new FormData(event.currentTarget);
    const code = plan?.code ?? String(values.get('code')).trim().toUpperCase();
    if (!plan && existingCodes.includes(code)) {
      setError('A package with this code already exists. Open that package to edit it.');
      return;
    }
    if (missing.length) {
      setError(`${missingText(missing)}.`);
      return;
    }
    const seatLimit = values.get('seatLimit');
    const trialDays = values.get('trialDays');
    setPending(true);
    setError('');
    try {
      await operatorRequest(
        '/operator/plans',
        {
          code,
          name: String(values.get('name')).trim(),
          modules,
          seatLimit: seatLimit ? Number(seatLimit) : null,
          trialDays: trialDays ? Number(trialDays) : null,
          active: values.has('active'),
        },
        key.current,
      );
      onSuccess();
      onClose();
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setPending(false);
    }
  }

  return (
    <Overlay title={plan ? 'Edit package' : 'New package'} onClose={() => !pending && onClose()} wide>
      <form onSubmit={submit}>
        <div className="form-fields">
          <label className="field">
            <span>Package code</span>
            <input
              name="code"
              defaultValue={plan?.code}
              readOnly={!!plan}
              required
              minLength={2}
              maxLength={40}
              pattern="[A-Za-z][A-Za-z0-9_]{1,39}"
              autoCapitalize="characters"
            />
            <em>Letters, numbers and underscores. Begin with a letter.</em>
          </label>
          <label className="field">
            <span>Package name</span>
            <input name="name" defaultValue={plan?.name} maxLength={120} required />
          </label>
          <label className="field">
            <span>Seat limit</span>
            <input
              name="seatLimit"
              type="number"
              min={1}
              max={100000}
              step={1}
              defaultValue={plan?.seatLimit ?? ''}
            />
            <em>Leave blank for unlimited seats.</em>
          </label>
          <label className="field">
            <span>Default trial (days)</span>
            <input
              name="trialDays"
              type="number"
              min={1}
              max={365}
              step={1}
              defaultValue={plan?.trialDays ?? ''}
            />
            <em>Leave blank for a package without a trial.</em>
          </label>
          <div className="op-modules-wrap">
            <ModulePicker selected={modules} onChange={setModules} legend="Sections in this package" />
          </div>
          <label className="platform-check">
            <input name="active" type="checkbox" defaultChecked={plan?.active ?? true} />
            <span>Available for new subscriptions</span>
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
            Save package
          </button>
        </div>
      </form>
    </Overlay>
  );
}
