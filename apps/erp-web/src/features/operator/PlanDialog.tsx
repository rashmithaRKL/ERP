import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { LoaderCircle } from 'lucide-react';
import { Overlay } from '../../components';
import { request } from '../../lib/api';
import { optionalModules } from '../subscription/modules';
import type { Plan } from './api';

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

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const values = new FormData(event.currentTarget);
    const code = plan?.code ?? String(values.get('code')).trim().toUpperCase();
    if (!plan && existingCodes.includes(code)) {
      setError('A plan with this code already exists. Open that plan to edit it.');
      return;
    }
    const seatLimit = values.get('seatLimit');
    const trialDays = values.get('trialDays');
    setPending(true);
    setError('');
    try {
      await request(
        '/operator/plans',
        {
          code,
          name: String(values.get('name')).trim(),
          modules: values.getAll('module'),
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
    <Overlay title={plan ? 'Edit plan' : 'New plan'} onClose={() => !pending && onClose()} wide>
      <form onSubmit={submit}>
        <div className="form-fields">
          <label className="field">
            <span>Plan code</span>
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
            <span>Plan name</span>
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
            <em>Leave blank for a plan without a trial.</em>
          </label>
          <fieldset className="platform-module-fields">
            <legend>Optional modules</legend>
            <p className="muted">Manufacturing core is included in every plan.</p>
            {optionalModules.map((module) => (
              <label key={module.code}>
                <input
                  name="module"
                  type="checkbox"
                  value={module.code}
                  defaultChecked={plan?.modules.includes(module.code)}
                />
                <span>{module.label}</span>
              </label>
            ))}
          </fieldset>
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
            Save plan
          </button>
        </div>
      </form>
    </Overlay>
  );
}
