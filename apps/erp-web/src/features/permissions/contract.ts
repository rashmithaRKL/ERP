import { request } from '../../lib/api';

/**
 * MB-7a: the typed client of the permission contract in `docs/api/permissions.openapi.json`. Its operations are
 * planned (`x-implementation-status`), not served yet: MB-7b, MB-7c and MB-7f implement them against these types.
 * `contract.test.ts` keeps the types, the operations and the enums equal to the OpenAPI document and the generated
 * catalogue (`docs/api/permissions.json`). Nothing in the app calls these functions until the server has them.
 */

/** A catalogue id such as `purchases.orders.approve`. `platform.*` ids belong to the platform operator. */
export type PermissionId = string;
export const PERMISSION_ID = /^[a-z][a-z0-9_]*(\.[a-z0-9_]+)+$/;

export const PERMISSION_KINDS = ['read', 'action', 'state', 'page', 'field', 'approval', 'platform'] as const;
export type PermissionKind = (typeof PERMISSION_KINDS)[number];

export const ORGANIZATIONAL_SCOPE_KINDS = ['company', 'branch', 'warehouse', 'department'] as const;
export const CONTEXT_SCOPE_KINDS = ['workspace', 'assigned', 'own'] as const;
export type OrganizationalScope = { kind: (typeof ORGANIZATIONAL_SCOPE_KINDS)[number]; resourceId: string };
export type ContextScope = { kind: (typeof CONTEXT_SCOPE_KINDS)[number] };
export type Scope = OrganizationalScope | ContextScope;

export type PermissionGrant = { id: PermissionId; scopes: Scope[] };

/** The fields `/api/auth/me` gains: tenant sessions list their effective grants, operator sessions none. */
export type TenantSessionPermissions = { kind: 'TENANT'; permissions: PermissionGrant[] };
export type OperatorSessionPermissions = { kind: 'OPERATOR' };
export type SessionPermissions = TenantSessionPermissions | OperatorSessionPermissions;

export const ROLE_KINDS = ['builtIn', 'custom'] as const;
export type RoleDefinition = { name: string; permissionIds: PermissionId[] };
export type Role = RoleDefinition & { id: string; kind: (typeof ROLE_KINDS)[number] };
export type RoleAssignment = { roleId: string; scopes: Scope[] };
export type UserAccess = { assignments: RoleAssignment[]; sensitivePermissionGrants?: PermissionGrant[] };

export type CataloguePermission = {
  id: PermissionId;
  kind: PermissionKind;
  description: string;
  modules: string[];
  builtInRoles: string[];
  conditional?: boolean;
  sensitive?: boolean;
};
export type PermissionCatalogue = { version: number; items: CataloguePermission[] };

/** The error code of a grant beyond the caller's authority, or of any `platform.*` permission in a workspace. */
export const PERMISSION_ESCALATION = 'PERMISSION_ESCALATION';

/** Whether a permission belongs to the platform operator (never granted in a workspace). */
export function isPlatformPermission(id: PermissionId) {
  return id.startsWith('platform.');
}

const segment = (id: string) => encodeURIComponent(id);

/** One function per planned operation, named by its `operationId`. Writes take an optional `Idempotency-Key`. */
export const permissionApi = {
  listPermissionCatalogue: () => request<PermissionCatalogue>('/admin/permissions'),
  listWorkspaceRoles: () => request<{ items: Role[] }>('/admin/roles'),
  createWorkspaceRole: (role: RoleDefinition, key?: string) => request<Role>('/admin/roles', role, key),
  updateWorkspaceRole: (roleId: string, role: RoleDefinition, key?: string) =>
    request<Role>(`/admin/roles/${segment(roleId)}`, role, key),
  getWorkspaceUserAccess: (userId: string) => request<UserAccess>(`/admin/users/${segment(userId)}/access`),
  replaceWorkspaceUserAccess: (userId: string, access: UserAccess, key?: string) =>
    request<UserAccess>(`/admin/users/${segment(userId)}/access`, access, key),
};
