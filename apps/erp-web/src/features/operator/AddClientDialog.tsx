import { useRef, useState } from 'react';
import type { FormEvent, ReactNode } from 'react';
import { LoaderCircle } from 'lucide-react';
import { Overlay } from '../../components';
import { newRequestKey } from '../../lib/idempotency';
import { requestedModules, validateClient } from './addClient';
import type { AccessChoice, ClientErrors } from './addClient';
import { provisionWorkspace } from './api';
import type { AdminActivation, ModuleTemplate, Plan, ProvisionValues, StarterPackage } from './api';
import { orderModules } from './moduleCatalog';
import { ModuleChips, ModulePicker } from './ModulePicker';

const empty: ProvisionValues = {
  name: '',
  location: '',
  currency: 'LKR',
  taxRegime: 'LK',
  planCode: '',
  industryPackage: '',
  trialEndsOn: '',
  adminName: '',
  adminEmail: '',
};

/**
 * Add client: business details, a package (or the package plus hand-picked sections) and the first administrator. On
 * success the parent shows the activation link once; nothing about the link is kept here.
 */
export function AddClientDialog({
  plans,
  packages,
  templates,
  onClose,
  issued,
}: {
  plans: Plan[];
  packages: StarterPackage[];
  templates: ModuleTemplate[];
  onClose: () => void;
  issued: (access: AdminActivation) => void;
}) {
  const active = plans.filter((plan) => plan.active);
  const key = useRef(newRequestKey());
  const [values, setValues] = useState<ProvisionValues>({ ...empty, planCode: active[0]?.code ?? '' });
  const [access, setAccess] = useState<AccessChoice>({ mode: 'package' });
  const [errors, setErrors] = useState<ClientErrors>({});
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  const plan = active.find((item) => item.code === values.planCode);
  const set = (name: keyof ProvisionValues) => (value: string) => {
    setValues((current) => ({ ...current, [name]: value }));
    setErrors((current) => ({ ...current, [name]: undefined }));
  };

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const found = validateClient(
      values,
      access,
      active.map((item) => item.code),
    );
    setErrors(found);
    if (Object.values(found).some(Boolean)) {
      setError('Check the highlighted fields.');
      return;
    }
    setPending(true);
    setError('');
    try {
      const result = await provisionWorkspace(values, key.current, requestedModules(access));
      onClose();
      issued(result);
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setPending(false);
    }
  }

  return (
    <Overlay
      title="Add client"
      subtitle="A new business with its own data and sign-ins."
      onClose={() => !pending && onClose()}
      wide
    >
      <form onSubmit={(event) => void submit(event)} noValidate>
        <div className="drawer-body op-form">
          <section className="op-form-section" aria-labelledby="add-client-business">
            <h3 id="add-client-business">Business</h3>
            <div className="form-fields">
              <TextField
                label="Business name"
                name="name"
                value={values.name}
                onChange={set('name')}
                error={errors.name}
                maxLength={160}
              />
              <TextField
                label="Site location"
                name="location"
                value={values.location}
                onChange={set('location')}
                error={errors.location}
                optional
                maxLength={160}
              />
              <TextField
                label="Currency code"
                name="currency"
                value={values.currency}
                onChange={set('currency')}
                error={errors.currency}
                hint="Three letters, for example LKR."
                maxLength={3}
              />
              <TextField
                label="Tax regime code"
                name="taxRegime"
                value={values.taxRegime}
                onChange={set('taxRegime')}
                error={errors.taxRegime}
                maxLength={20}
              />
            </div>
          </section>
          <section className="op-form-section" aria-labelledby="add-client-access">
            <h3 id="add-client-access">Package and sections</h3>
            <div className="form-fields">
              <Field label="Package" error={errors.planCode} name="planCode">
                <select
                  id="add-client-planCode"
                  value={values.planCode}
                  aria-invalid={!!errors.planCode}
                  onChange={(event) => {
                    set('planCode')(event.currentTarget.value);
                    if (access.mode === 'custom') {
                      const next = active.find((item) => item.code === event.currentTarget.value);
                      setAccess({ mode: 'custom', modules: orderModules(next?.modules ?? []) });
                    }
                  }}
                >
                  {!active.length && <option value="">No active package</option>}
                  {active.map((item) => (
                    <option key={item.code} value={item.code}>
                      {item.name}
                    </option>
                  ))}
                </select>
              </Field>
              <TextField
                label="Trial end"
                name="trialEndsOn"
                type="date"
                value={values.trialEndsOn}
                onChange={set('trialEndsOn')}
                error={errors.trialEndsOn}
                optional
                hint="The first read-only date. Blank uses the package’s trial length."
              />
            </div>
            <div className="op-choice" role="radiogroup" aria-label="Sections">
              <label>
                <input
                  type="radio"
                  name="access"
                  checked={access.mode === 'package'}
                  onChange={() => setAccess({ mode: 'package' })}
                />
                <span>
                  <strong>Use the package’s sections</strong>
                  {plan && <ModuleChips codes={plan.modules} />}
                </span>
              </label>
              <label>
                <input
                  type="radio"
                  name="access"
                  checked={access.mode === 'custom'}
                  onChange={() => setAccess({ mode: 'custom', modules: orderModules(plan?.modules ?? []) })}
                />
                <span>
                  <strong>Choose sections for this client</strong>
                  <small>Start from the package and tick or untick sections.</small>
                </span>
              </label>
            </div>
            {access.mode === 'custom' && (
              <>
                {templates.length > 0 && (
                  <div className="op-templates" role="group" aria-label="Quick apply a template">
                    <span>Quick apply:</span>
                    {templates.map((template) => (
                      <button
                        key={template.code}
                        type="button"
                        className="button secondary small"
                        onClick={() => setAccess({ mode: 'custom', modules: orderModules(template.modules) })}
                      >
                        {template.name}
                      </button>
                    ))}
                  </div>
                )}
                <ModulePicker
                  selected={access.modules}
                  onChange={(modules) => {
                    setAccess({ mode: 'custom', modules });
                    setErrors((current) => ({ ...current, modules: undefined }));
                  }}
                />
                {errors.modules && (
                  <p className="form-error" role="alert">
                    {errors.modules}
                  </p>
                )}
              </>
            )}
            {packages.length > 0 && (
              <div className="form-fields">
                <Field
                  label="Industry starter data"
                  name="industryPackage"
                  optional
                  hint="Sample records and workflows for the industry. Leave empty for a blank start."
                >
                  <select
                    id="add-client-industryPackage"
                    value={values.industryPackage}
                    onChange={(event) => set('industryPackage')(event.currentTarget.value)}
                  >
                    <option value="">None</option>
                    {packages.map((item) => (
                      <option key={item.code} value={item.code}>
                        {item.name}
                      </option>
                    ))}
                  </select>
                </Field>
              </div>
            )}
          </section>
          <section className="op-form-section" aria-labelledby="add-client-admin">
            <h3 id="add-client-admin">First administrator</h3>
            <p className="muted">They receive a one-time activation link to choose their own password.</p>
            <div className="form-fields">
              <TextField
                label="Name"
                name="adminName"
                value={values.adminName}
                onChange={set('adminName')}
                error={errors.adminName}
                maxLength={160}
              />
              <TextField
                label="Email"
                name="adminEmail"
                type="email"
                value={values.adminEmail}
                onChange={set('adminEmail')}
                error={errors.adminEmail}
                maxLength={254}
              />
            </div>
          </section>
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
          <button className="button primary" disabled={pending || !active.length}>
            {pending && <LoaderCircle size={16} className="spin" />}
            Create client
          </button>
        </div>
      </form>
    </Overlay>
  );
}

function Field({
  label,
  name,
  error,
  hint,
  optional,
  children,
}: {
  label: string;
  name: string;
  error?: string;
  hint?: string;
  optional?: boolean;
  children: ReactNode;
}) {
  return (
    <div className="field">
      <label htmlFor={`add-client-${name}`}>
        {label}
        {optional && <small>Optional</small>}
      </label>
      {children}
      {error ? (
        <em className="op-field-error" id={`add-client-${name}-error`}>
          {error}
        </em>
      ) : (
        hint && <em>{hint}</em>
      )}
    </div>
  );
}

function TextField({
  label,
  name,
  value,
  onChange,
  error,
  hint,
  optional,
  type = 'text',
  maxLength,
}: {
  label: string;
  name: keyof ProvisionValues;
  value: string;
  onChange: (value: string) => void;
  error?: string;
  hint?: string;
  optional?: boolean;
  type?: string;
  maxLength?: number;
}) {
  return (
    <Field label={label} name={name} error={error} hint={hint} optional={optional}>
      <input
        id={`add-client-${name}`}
        name={name}
        type={type}
        value={value}
        maxLength={maxLength}
        autoComplete="off"
        aria-invalid={!!error}
        aria-describedby={error ? `add-client-${name}-error` : undefined}
        onChange={(event) => onChange(event.currentTarget.value)}
      />
    </Field>
  );
}
