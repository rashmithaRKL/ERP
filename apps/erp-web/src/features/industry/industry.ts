/**
 * V83 industry starter packages: response types and pure helpers for Administration → Industry packages. The server
 * plans every preview and apply; the client only builds the query (sections, work-center mapping, exclusions) and
 * labels what comes back.
 */

export const BASE = '/admin/industry-packages';

export type EntryStatus =
  'CREATE' | 'EXISTS' | 'CONFLICT' | 'EXCLUDED' | 'UNAVAILABLE' | 'NOT_SELECTED' | 'NOT_ENTITLED';

export const STATUSES: EntryStatus[] = [
  'CREATE',
  'EXISTS',
  'CONFLICT',
  'EXCLUDED',
  'UNAVAILABLE',
  'NOT_SELECTED',
  'NOT_ENTITLED',
];

/** Plain-language status names (always shown as text, never as colour only). */
export const STATUS_LABEL: Record<EntryStatus, string> = {
  CREATE: 'Will be created',
  EXISTS: 'Already exists',
  CONFLICT: 'Conflict',
  EXCLUDED: 'Excluded',
  UNAVAILABLE: 'Cannot be created',
  NOT_SELECTED: 'Section not selected',
  NOT_ENTITLED: 'Not in your plan',
};

export const STATUS_TONE: Record<EntryStatus, 'green' | 'amber' | 'red' | 'blue' | 'gray'> = {
  CREATE: 'green',
  EXISTS: 'blue',
  CONFLICT: 'red',
  EXCLUDED: 'gray',
  UNAVAILABLE: 'amber',
  NOT_SELECTED: 'gray',
  NOT_ENTITLED: 'gray',
};

export type Counts = Partial<Record<EntryStatus, number>>;

export type LastApplied = {
  id: string;
  number: string;
  package_version: string;
  created_count: number;
  skipped_count: number;
  applied_by_name: string;
  applied_at: string;
};

export type PackageCard = {
  code: string;
  name: string;
  version: string;
  description: string;
  disclaimer?: string | null;
  codePrefix: string;
  sha256: string;
  contents: Record<string, number>;
  versions: { version: string; sha256: string; contents: Record<string, number> }[];
  lastApplied: LastApplied | null;
  updateAvailable: boolean;
  /** V133: a shop start pack's shop block (null for a manufacturing package). */
  shop?: ShopHeader | null;
};

/** V133 the `shop` block of a shop start pack (format version 2). */
export type ShopHeader = {
  type: string;
  tagline: string;
  features: string[];
  modules: string[];
  overviewCards: string[];
  roles: { key: string; label: string; role: string; description?: string | null }[];
  receipt: { header: string; footer: string; maxDiscountPct: number | null } | null;
  taxRegimeVersion: string | null;
  expiryAlerts: { category: string; days: number }[];
};

/** `optIn` (V133 TAXES): left out unless chosen, also by an empty section list. */
export type SectionInfo = { section: string; label: string; optIn?: boolean };

export type PackageList = { items: PackageCard[]; sections: SectionInfo[] };

export type PreviewEntry = {
  section: string;
  key: string;
  code: string;
  name: string;
  detail?: string | null;
  status: EntryStatus;
  reason?: string | null;
  existing_id?: string | null;
  existing_label?: string | null;
};

export type PreviewSection = {
  section: string;
  label: string;
  module: string | null;
  entitled: boolean;
  selected: boolean;
  total: number;
  counts: Counts;
};

export type WorkCenterChoice = {
  type: string;
  kind: string;
  name: string;
  code: string;
  mapping: string;
  machine_id?: string | null;
  machine_label?: string | null;
};

export type Machine = { id: string; code: string; name: string; kind: string };

export type Preview = {
  package: Omit<PackageCard, 'contents' | 'versions' | 'lastApplied' | 'updateAvailable'>;
  readOnly: boolean;
  sections: PreviewSection[];
  workCenters: WorkCenterChoice[];
  machines: Machine[];
  entries: PreviewEntry[];
  totals: Counts;
  blockers: string[];
  canApply: boolean;
  history: LastApplied[];
  disclaimer?: string;
};

export type ApplyResult = {
  id: string;
  number: string;
  package: string;
  version: string;
  created: number;
  skipped: number;
  drafts: number;
};

export type Application = LastApplied & {
  package_code: string;
  package_name: string;
  sections: string[];
  source: 'ADMINISTRATION' | 'PROVISIONING';
  drafts_waiting: number;
};

export type AppliedObject = {
  seq: number;
  section: string;
  template_code: string;
  object_kind: string;
  object_id: string;
  label: string;
  created_status: string | null;
  current_status: string | null;
};

export type ApplicationDetail = Application & {
  content_sha256: string;
  counts: Record<string, number>;
  skipped: { section: string; code: string; name: string; status: string; reason?: string }[];
  objects: AppliedObject[];
};

/** What the administrator chose in the wizard. `workCenters` holds only the overrides of the suggested mapping. */
export type Selection = { sections: string[]; workCenters: Record<string, string>; exclude: string[] };

/** The preview URL for a selection (comma-separated parameters, as the server reads them). */
export function previewPath(code: string, version: string, selection: Selection) {
  const search = new URLSearchParams();
  if (selection.sections.length) search.set('sections', selection.sections.join(','));
  const mapping = Object.entries(selection.workCenters)
    .filter(([, value]) => value)
    .map(([type, value]) => `${type}:${value}`);
  if (mapping.length) search.set('workCenters', mapping.join(','));
  if (selection.exclude.length) search.set('exclude', selection.exclude.join(','));
  const query = search.toString();
  return `${BASE}/${encodeURIComponent(code)}/versions/${encodeURIComponent(version)}/preview${query ? `?${query}` : ''}`;
}

/** The wizard's starting sections: every section the version has, except the opt-in ones (the VAT codes). */
export function defaultSections(sections: SectionInfo[], contents: Record<string, number>) {
  return sections.filter((s) => contents[s.section] && !s.optIn).map((s) => s.section);
}

/** The apply command body for the same selection. */
export function applyBody(selection: Selection) {
  return {
    sections: selection.sections,
    workCenters: selection.workCenters,
    exclude: selection.exclude,
  };
}

/** Adds or removes `key` from the excluded entries. */
export function toggleExclude(exclude: string[], key: string) {
  return exclude.includes(key) ? exclude.filter((k) => k !== key) : [...exclude, key];
}

/** Entries filtered by status and section ('' = all). */
export function filterEntries(entries: PreviewEntry[], status: string, section: string) {
  return entries.filter((e) => (!status || e.status === status) && (!section || e.section === section));
}

/** Whether an entry can be excluded (created or conflicting) or included again (excluded). */
export const excludable = (status: EntryStatus) =>
  status === 'CREATE' || status === 'CONFLICT' || status === 'EXCLUDED';

/** A one-line summary of the totals, e.g. "12 to create · 3 already exist · 1 conflict". */
export function totalsLine(totals: Counts) {
  const parts: string[] = [];
  const n = (s: EntryStatus) => totals[s] ?? 0;
  if (n('CREATE')) parts.push(`${n('CREATE')} to create`);
  if (n('EXISTS')) parts.push(`${n('EXISTS')} already ${n('EXISTS') === 1 ? 'exists' : 'exist'}`);
  if (n('CONFLICT')) parts.push(`${n('CONFLICT')} ${n('CONFLICT') === 1 ? 'conflict' : 'conflicts'}`);
  if (n('EXCLUDED')) parts.push(`${n('EXCLUDED')} excluded`);
  if (n('UNAVAILABLE')) parts.push(`${n('UNAVAILABLE')} cannot be created`);
  if (n('NOT_ENTITLED')) parts.push(`${n('NOT_ENTITLED')} not in your plan`);
  return parts.length ? parts.join(' · ') : 'Nothing in the selected sections';
}

/** Where a created record (or the list it belongs to) opens in the app. */
export function objectLink(kind: string) {
  switch (kind) {
    case 'BOM':
      return '/boms';
    case 'ROUTING':
      return '/routings';
    case 'ITEM':
    case 'ITEM_CATEGORY':
    case 'UNIT':
      return '/products';
    case 'WORK_CENTER':
      return '/machines';
    case 'DEFECT_CODE':
    case 'INSPECTION_PLAN':
      return '/quality?tab=plans';
    case 'MAINTENANCE_PLAN':
      return '/maintenance?tab=plans';
    case 'GL_ACCOUNT':
      return '/accounting?tab=chart';
    case 'APPROVAL_POLICY':
      return '/settings?tab=policies';
    case 'REORDER_RULE':
      return '/products';
    case 'POS_PRICE':
      return '/pos?tab=prices';
    case 'POS_REGISTER':
      return '/pos?tab=setup';
    case 'EXPIRY_ALERT':
      return '/waste';
    case 'TAX_REGIME':
      return '/settings?tab=taxes';
    case 'SHOP_PROFILE':
      return '/settings?tab=shop-type';
    default:
      return '/settings?tab=industry';
  }
}

/** Number of template entries a package version has, over all sections. */
export const contentTotal = (contents: Record<string, number>) =>
  Object.values(contents).reduce((sum, n) => sum + n, 0);
