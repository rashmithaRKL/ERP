import catalog from '../../../../../services/erp-api/src/main/resources/entitlements/modules.json';
import type { User } from '../../lib/api';

export const modules = catalog.modules;
export const optionalModules = modules.filter((module) => !module.core);
const core = modules.find((module) => module.core)?.code;
const pages = new Map(modules.flatMap((module) => module.pages.map((path) => [path, module.code] as const)));

export function pageModule(path: string) {
  return pages.get(path);
}

/** Earlier API releases do not send entitlements. All modules were available on those releases. */
export function hasModule(user: User, module: string | undefined) {
  return !module || module === core || !user.entitlements || user.entitlements.modules.includes(module);
}

export function canNavigate(user: User, route: { roles?: string[]; module?: string }) {
  if (user.role === 'CASHIER' && route.module !== 'POS') return false;
  return (!route.roles || route.roles.includes(user.role)) && hasModule(user, route.module);
}

export function moduleLabel(code: string) {
  return modules.find((module) => module.code === code)?.label ?? code;
}
