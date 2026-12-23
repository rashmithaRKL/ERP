import { describe, expect, it, vi } from 'vitest';
import { request } from '../../lib/api';
import {
  CONTEXT_SCOPE_KINDS,
  ORGANIZATIONAL_SCOPE_KINDS,
  PERMISSION_ESCALATION,
  PERMISSION_ID,
  PERMISSION_KINDS,
  ROLE_KINDS,
  isPlatformPermission,
  permissionApi,
} from './contract';

vi.mock('../../lib/api', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../../lib/api')>()),
  request: vi.fn(),
}));

type Json = Record<string, unknown>;
type Operation = { operationId: string };
type CatalogueRow = { id: string; kind: string; roles: string[]; principal?: string; modules: string[] };

/** A file of the repository's `docs/api` folder (node:fs without @types/node, as in themeTokens.test.ts). */
async function doc(name: string): Promise<Json> {
  const fs = (await import(/* @vite-ignore */ 'node:' + 'fs')) as {
    readFileSync: (path: URL, encoding: 'utf8') => string;
  };
  return JSON.parse(
    fs.readFileSync(new URL(`../../../../../docs/api/${name}`, import.meta.url), 'utf8'),
  ) as Json;
}

const schemas = async () => ((await doc('permissions.openapi.json')).components as Json).schemas as Json;
const enumOf = (schema: unknown) => (schema as { enum: string[] }).enum;
const property = (schema: unknown, name: string) => (schema as { properties: Json }).properties[name];

describe('permission contract (MB-7a)', () => {
  it('has a client function for every planned operation, called with its method and path', async () => {
    const paths = (await doc('permissions.openapi.json')).paths as Record<string, Record<string, Operation>>;
    const operations = new Map<string, string>();
    for (const [path, item] of Object.entries(paths))
      for (const [method, operation] of Object.entries(item))
        if (operation?.operationId) operations.set(operation.operationId, `${method.toUpperCase()} ${path}`);
    // The session permissions extend the existing session request (lib/api `session()`).
    operations.delete('getSessionPermissions');
    expect(Object.keys(permissionApi).sort()).toEqual([...operations.keys()].sort());

    const mocked = vi.mocked(request);
    const role = { name: 'POS team', permissionIds: ['page.pos.open'] };
    const access = {
      assignments: [{ roleId: 'role-1', scopes: [{ kind: 'branch' as const, resourceId: 'b-1' }] }],
    };
    const calls: [keyof typeof permissionApi, () => Promise<unknown>][] = [
      ['listPermissionCatalogue', () => permissionApi.listPermissionCatalogue()],
      ['listWorkspaceRoles', () => permissionApi.listWorkspaceRoles()],
      ['createWorkspaceRole', () => permissionApi.createWorkspaceRole(role, 'key-create-1')],
      ['updateWorkspaceRole', () => permissionApi.updateWorkspaceRole('role 1', role, 'key-update-1')],
      ['getWorkspaceUserAccess', () => permissionApi.getWorkspaceUserAccess('user-1')],
      [
        'replaceWorkspaceUserAccess',
        () => permissionApi.replaceWorkspaceUserAccess('user-1', access, 'key-access-1'),
      ],
    ];
    expect(calls.map(([name]) => name).sort()).toEqual(Object.keys(permissionApi).sort());
    for (const [name, call] of calls) {
      mocked.mockClear();
      mocked.mockResolvedValueOnce({});
      await call();
      const [url, body, key] = mocked.mock.calls[0];
      // request() sends GET without a body and POST with one.
      const method = body === undefined ? 'GET' : 'POST';
      const template = url
        .replace(/^\/admin\/roles\/[^/]+$/, '/admin/roles/{roleId}')
        .replace(/^\/admin\/users\/[^/]+\/access$/, '/admin/users/{userId}/access');
      expect(`${method} ${template}`, name).toBe(operations.get(name));
      if (method === 'POST') expect(key, name).toMatch(/^[a-zA-Z0-9_-]{8,120}$/);
    }
    mocked.mockClear();
    mocked.mockResolvedValueOnce({});
    await permissionApi.updateWorkspaceRole('role/1', role);
    expect(mocked.mock.calls[0][0]).toBe('/admin/roles/role%2F1');
  });

  it('keeps the enums and the id pattern equal to the OpenAPI document', async () => {
    const s = await schemas();
    expect(enumOf(s.PermissionKind)).toEqual([...PERMISSION_KINDS]);
    expect(enumOf(property(s.OrganizationalScope, 'kind'))).toEqual([...ORGANIZATIONAL_SCOPE_KINDS]);
    expect(enumOf(property(s.ContextScope, 'kind'))).toEqual([...CONTEXT_SCOPE_KINDS]);
    expect(enumOf(property((s.Role as { allOf: unknown[] }).allOf[1], 'kind'))).toEqual([...ROLE_KINDS]);
    expect((s.PermissionId as { pattern: string }).pattern).toBe(PERMISSION_ID.source);
    const responses = ((await doc('permissions.openapi.json')).components as Json).responses as Json;
    expect(JSON.stringify(responses.GrantForbidden)).toContain(PERMISSION_ESCALATION);
  });

  it('describes the generated catalogue: ids, kinds and platform permissions outside the workspace roles', async () => {
    const catalogue = await doc('permissions.json');
    const rows = catalogue.permissions as CatalogueRow[];
    expect(rows.length).toBeGreaterThan(500);
    expect(catalogue.version).toBe(1);
    expect(catalogue.platformPrincipal).toBe('PLATFORM_OPERATOR');
    for (const row of rows) {
      expect(row.id, row.id).toMatch(PERMISSION_ID);
      expect(PERMISSION_KINDS, row.id).toContain(row.kind);
      expect(isPlatformPermission(row.id), row.id).toBe(row.kind === 'platform');
      if (row.kind === 'platform') {
        expect(row.roles, row.id).toEqual([]);
        expect(row.principal, row.id).toBe('PLATFORM_OPERATOR');
      } else
        expect(row.roles.length === 0 || row.roles.includes('ADMIN') || row.kind === 'approval', row.id).toBe(
          true,
        );
    }
    const counts = catalogue.counts as Record<string, number>;
    for (const kind of PERMISSION_KINDS)
      expect(rows.filter((row) => row.kind === kind).length, kind).toBe(counts[kind]);
  });
});
