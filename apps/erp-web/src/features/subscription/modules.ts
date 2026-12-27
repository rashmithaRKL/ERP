import catalog from '../../../../../services/erp-api/src/main/resources/entitlements/modules.json';
import type { User } from '../../lib/api';

export const modules = catalog.modules;
export const optionalModules = modules.filter((module) => !module.core);
const core = modules.find((module) => module.core)?.code;
const pages = new Map(modules.flatMap((module) => module.pages.map((path) => [path, module.code] as const)));

export function pageModule(path: string) {
  return pages.get(path);
}

const known = new Set(modules.map((module) => module.code));

/**
 * Earlier API releases do not send entitlements. All modules were available on those releases. A code the catalog
 * does not list yet (a tab tagged for a newer catalog, such as V113 `WAREHOUSE`) is treated as included.
 */
export function hasModule(user: User, module: string | undefined) {
  return (
    !module ||
    module === core ||
    !known.has(module) ||
    !user.entitlements ||
    user.entitlements.modules.includes(module)
  );
}

/** V133: a page the owner switched off on Settings → Shop type leaves the navigation. */
export function shopHides(user: User, path: string | undefined) {
  return !!path && !!user.shop?.hiddenPages.includes(path);
}

export function canNavigate(user: User, route: { roles?: string[]; module?: string; path?: string }) {
  if (user.role === 'CASHIER' && route.module !== 'POS') return false;
  if (shopHides(user, route.path)) return false;
  return (!route.roles || route.roles.includes(user.role)) && hasModule(user, route.module);
}

export function moduleLabel(code: string) {
  return modules.find((module) => module.code === code)?.label ?? code;
}
