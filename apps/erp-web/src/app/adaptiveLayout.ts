import { detectPlatform, legacyPlatform } from './platform';

/** Platform styling is a hint. Layout follows the viewport, including resized and split windows. */
export function mobileAppearance(userAgent: string, touchPoints: number) {
  return legacyPlatform(detectPlatform(userAgent, touchPoints));
}

const roleDestinations: Record<string, string[]> = {
  PLANNER: ['/planning', '/manufacturing', '/inventory'],
  WAREHOUSE: ['/inventory', '/purchasing', '/manufacturing'],
  OPERATOR: ['/shopfloor', '/manufacturing', '/schedule'],
  QUALITY: ['/quality', '/traceability', '/inventory'],
  SALES: ['/sales', '/inventory', '/receivables'],
  MAINTENANCE: ['/maintenance', '/machines', '/schedule'],
  FINANCE: ['/accounting', '/receivables', '/payables'],
  // V82: the HR role works on the Workforce page (employees, rosters, attendance, leave, payroll preparation).
  HR: ['/workforce'],
};

export function quickDestinations<T extends { path: string }>(visible: T[], role: string): T[] {
  const ordered = [
    '/',
    ...(roleDestinations[role] ?? []),
    '/inventory',
    '/manufacturing',
    '/sales',
    ...visible.map(({ path }) => path),
  ];
  return [...new Set(ordered)].flatMap((path) => visible.filter((item) => item.path === path)).slice(0, 4);
}
