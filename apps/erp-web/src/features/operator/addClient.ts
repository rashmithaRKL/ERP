import { operatorApi, provisionWorkspace } from './api';
import type { AdminActivation, ProvisionValues } from './api';
import { catalog, missingDependencies, missingText, moduleChange, orderModules } from './moduleCatalog';
import type { CatalogModule } from './moduleCatalog';

/**
 * Client-side checks of the "Add client" form, mirroring the API's Bean Validation (`OperatorCommands.Provision`) so
 * the operator sees every problem at once. The API stays the authority.
 */
export const CURRENCY = /^[A-Z]{3}$/;
export const TAX_REGIME = /^[A-Z]{2}[A-Z0-9_-]{0,18}$/;
const EMAIL = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;

export type AccessChoice = { mode: 'package' } | { mode: 'custom'; modules: string[] };

export type ClientErrors = Partial<Record<keyof ProvisionValues | 'modules', string>>;

export function validateClient(
  values: ProvisionValues,
  access: AccessChoice,
  activePlans: string[],
  list: CatalogModule[] = catalog,
): ClientErrors {
  const errors: ClientErrors = {};
  const name = values.name.trim();
  if (!name) errors.name = 'Enter the client’s business name.';
  else if (name.length > 160) errors.name = 'Use at most 160 characters.';
  if (values.location.trim().length > 160) errors.location = 'Use at most 160 characters.';
  if (!CURRENCY.test(values.currency.trim().toUpperCase()))
    errors.currency = 'Enter a three-letter ISO currency code, for example LKR.';
  if (!TAX_REGIME.test(values.taxRegime.trim().toUpperCase()))
    errors.taxRegime = 'Enter a tax regime code that starts with two letters, for example LK.';
  if (!activePlans.includes(values.planCode)) errors.planCode = 'Choose a package.';
  if (values.trialEndsOn && values.trialEndsOn < todayIso())
    errors.trialEndsOn = 'Choose today or a later date.';
  const adminName = values.adminName.trim();
  if (!adminName) errors.adminName = 'Enter the administrator’s name.';
  else if (adminName.length > 160) errors.adminName = 'Use at most 160 characters.';
  const email = values.adminEmail.trim();
  if (!EMAIL.test(email) || email.length > 254) errors.adminEmail = 'Enter a valid email address.';
  if (access.mode === 'custom') {
    const chosen = orderModules(access.modules, list);
    const missing = missingDependencies(chosen, list);
    if (!chosen.length) errors.modules = 'Tick at least one section for this client.';
    else if (missing.length) errors.modules = `${missingText(missing, list)}.`;
  }
  return errors;
}

/** The `modules` override sent with the request: none when the package's own modules are used. */
export function requestedModules(access: AccessChoice, list: CatalogModule[] = catalog) {
  return access.mode === 'custom' ? orderModules(access.modules, list) : undefined;
}

/**
 * Creates the client, then (when the operator chose sections that differ from the package's) sets its own sections.
 * V113 provisioning has no `modules` field, so this is a second command with its own idempotency key. The activation
 * link from the first command is always returned: when the second fails, `warning` says so and the client keeps the
 * package's sections until they are set on its Sections tab.
 */
export async function createClient(
  values: ProvisionValues,
  access: AccessChoice,
  planModules: string[],
  keys: { provision: string; modules: string },
  list: CatalogModule[] = catalog,
): Promise<{ access: AdminActivation; warning?: string }> {
  const created = await provisionWorkspace(values, keys.provision);
  const result = { adminEmail: created.adminEmail, activation: created.activation };
  const wanted = requestedModules(access, list);
  if (!wanted) return { access: result };
  const change = moduleChange(planModules, wanted, list);
  if (!change.added.length && !change.removed.length) return { access: result };
  try {
    const state = await operatorApi.modules(created.id);
    await operatorApi.saveModules(
      created.id,
      {
        modules: wanted,
        expectedRevision: state.revision,
        reason: 'Sections chosen when the client was added',
      },
      keys.modules,
    );
    return { access: result };
  } catch (e) {
    return {
      access: result,
      warning: `Client created with the package’s sections. Its chosen sections were not saved (${(e as Error).message}); set them on the client’s Sections tab.`,
    };
  }
}

function todayIso() {
  const now = new Date();
  return `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}-${String(now.getDate()).padStart(2, '0')}`;
}
