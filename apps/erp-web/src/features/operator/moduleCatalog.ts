import { modules as sharedCatalog } from '../subscription/modules';

/**
 * The module catalog as the operator console reads it (`entitlements/modules.json`, shared with the API). MB-0h adds
 * `requires` (modules that must be on first) and `group` (the heading the module is listed under); both are optional
 * here so the console also works with a catalog that does not have them yet.
 */
export type CatalogModule = {
  code: string;
  label: string;
  description: string;
  core: boolean;
  requires?: string[];
  group?: string;
};

export const catalog = sharedCatalog as CatalogModule[];

/** The modules every client has: they are listed, ticked and cannot be removed. */
export function coreCodes(list: CatalogModule[] = catalog) {
  return list.filter((module) => module.core).map((module) => module.code);
}

export function moduleName(code: string, list: CatalogModule[] = catalog) {
  return list.find((module) => module.code === code)?.label ?? code;
}

export function requirementsOf(code: string, list: CatalogModule[] = catalog) {
  const core = new Set(coreCodes(list));
  return (list.find((module) => module.code === code)?.requires ?? []).filter((need) => !core.has(need));
}

/** `code` with everything it needs, directly or through another module (core modules left out). */
export function withRequirements(code: string, list: CatalogModule[] = catalog) {
  const result = new Set<string>();
  const visit = (next: string) => {
    if (result.has(next)) return;
    result.add(next);
    requirementsOf(next, list).forEach(visit);
  };
  visit(code);
  return [...result];
}

/** Selected modules that need `code` (so `code` cannot be removed while they stay on). */
export function neededBy(code: string, selected: string[], list: CatalogModule[] = catalog) {
  return selected.filter((other) => other !== code && requirementsOf(other, list).includes(code));
}

/** The plain hint shown under a module: "Warehouse needs Inventory". */
export function dependencyHint(code: string, list: CatalogModule[] = catalog) {
  const needs = requirementsOf(code, list);
  return needs.length
    ? `${moduleName(code, list)} needs ${listText(needs.map((need) => moduleName(need, list)))}`
    : '';
}

export type MissingDependency = { module: string; missing: string[] };

/** Every selected module whose requirements are not all selected. */
export function missingDependencies(selected: string[], list: CatalogModule[] = catalog) {
  const on = new Set(selected);
  return selected
    .map((module) => ({ module, missing: requirementsOf(module, list).filter((need) => !on.has(need)) }))
    .filter((item) => item.missing.length > 0) as MissingDependency[];
}

export function missingText(missing: MissingDependency[], list: CatalogModule[] = catalog) {
  return missing
    .map(
      ({ module, missing: needs }) =>
        `${moduleName(module, list)} needs ${listText(needs.map((need) => moduleName(need, list)))}`,
    )
    .join('. ');
}

/**
 * Ticks or unticks a module. Ticking adds what it needs. Unticking is refused (selection unchanged) while another
 * selected module needs it; core modules never change.
 */
export function toggleModule(selected: string[], code: string, on: boolean, list: CatalogModule[] = catalog) {
  const core = new Set(coreCodes(list));
  if (core.has(code)) return selected;
  if (on) return orderModules([...new Set([...selected, ...withRequirements(code, list)])], list);
  if (neededBy(code, selected, list).length) return selected;
  return selected.filter((module) => module !== code);
}

/** Optional modules only, in catalog order, unknown codes last. */
export function orderModules(codes: string[], list: CatalogModule[] = catalog) {
  const core = new Set(coreCodes(list));
  const order = new Map(list.map((module, index) => [module.code, index]));
  return [...new Set(codes)]
    .filter((code) => !core.has(code))
    .sort((a, b) => (order.get(a) ?? 999) - (order.get(b) ?? 999) || a.localeCompare(b));
}

export type ModuleChange = { added: string[]; removed: string[]; unchanged: string[] };

export function moduleChange(
  before: string[],
  after: string[],
  list: CatalogModule[] = catalog,
): ModuleChange {
  const was = new Set(orderModules(before, list));
  const now = new Set(orderModules(after, list));
  return {
    added: [...now].filter((code) => !was.has(code)),
    removed: [...was].filter((code) => !now.has(code)),
    unchanged: [...now].filter((code) => was.has(code)),
  };
}

/** Console headings for the V113 catalog codes (the catalog itself has no grouping). */
const moduleGroups: Record<string, string> = {
  INVENTORY: 'Stock',
  WAREHOUSE: 'Stock',
  POS: 'Selling and accounts',
  SALES_PROCUREMENT: 'Selling and accounts',
  FINANCE: 'Selling and accounts',
  MANUFACTURING: 'Manufacturing',
  QUALITY: 'Manufacturing',
  MAINTENANCE: 'Manufacturing',
  SCHEDULING_PERFORMANCE: 'Manufacturing',
  TELEMETRY: 'Manufacturing',
  WORKFORCE: 'Manufacturing',
  ANALYTICS: 'Insights',
};
const groupOrder = ['Stock', 'Selling and accounts', 'Manufacturing', 'Insights', 'Other sections'];
const CORE_GROUP = 'Included for every client';

/** The catalog under its headings: core first, then the console's groups; an unknown code goes under "Other sections". */
export function groupModules(list: CatalogModule[] = catalog) {
  const groups = new Map<string, CatalogModule[]>();
  for (const module of list) {
    const group = module.core ? CORE_GROUP : (module.group ?? moduleGroups[module.code] ?? 'Other sections');
    groups.set(group, [...(groups.get(group) ?? []), module]);
  }
  const rank = (name: string) => {
    if (name === CORE_GROUP) return -1;
    const index = groupOrder.indexOf(name);
    return index < 0 ? groupOrder.length - 1 : index;
  };
  return [...groups.entries()]
    .map(([group, items]) => ({ group, modules: items }))
    .sort((a, b) => rank(a.group) - rank(b.group));
}

function listText(items: string[]) {
  if (items.length < 2) return items.join('');
  return `${items.slice(0, -1).join(', ')} and ${items[items.length - 1]}`;
}
