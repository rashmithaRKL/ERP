import { provisionWorkspace } from './api';
import type { AdminActivation, ProvisionValues } from './api';
import { catalog, missingDependencies, missingText, orderModules } from './moduleCatalog';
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
    // Owner decision (security review, 22 December 2026): no ticked section is allowed and means the base only.
    if (missing.length) errors.modules = `${missingText(missing, list)}.`;
  }
  return errors;
}

/** The `modules` override sent with the request: none when the package's own modules are used. */
export function requestedModules(access: AccessChoice, list: CatalogModule[] = catalog) {
  return access.mode === 'custom' ? orderModules(access.modules, list) : undefined;
}

/**
 * Creates the client in one command (`POST /operator/workspaces` with `modules`, V113): the package's sections send no
 * `modules` (the client follows its package); hand-picked sections are sent as chosen and become the client's own
 * unless they are exactly the package's. A dependency or other refusal fails the whole command, so nothing is half made.
 */
export async function createClient(
  values: ProvisionValues,
  access: AccessChoice,
  key: string,
  list: CatalogModule[] = catalog,
): Promise<AdminActivation & { id: string; modules: string[] }> {
  const created = await provisionWorkspace(values, key, requestedModules(access, list));
  return {
    id: created.id,
    modules: created.modules,
    adminEmail: created.adminEmail,
    activation: created.activation,
  };
}

function todayIso() {
  const now = new Date();
  return `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}-${String(now.getDate()).padStart(2, '0')}`;
}
