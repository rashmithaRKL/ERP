import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { LoaderCircle } from 'lucide-react';
import { Overlay } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { text } from '../../lib/format';
import { READ_ONLY_HINT } from '../licensing/licence';
import { QueryState } from './shared';
import { userSiteAccessKey, userSiteAccessPath, useSiteCatalog } from './siteAccess';
import type { SiteCatalog, UserSiteAccess } from './siteAccess';

export function SiteAccessDialog({
  user,
  readOnly,
  onClose,
  onSaved,
}: {
  user: Row;
  readOnly: boolean;
  onClose: () => void;
  onSaved: () => void;
}) {
  const qc = useQueryClient();
  const catalog = useSiteCatalog();
  const queryKey = userSiteAccessKey(user.id);
  const path = userSiteAccessPath(user.id);
  const access = useQuery({
    queryKey,
    queryFn: () => request<UserSiteAccess>(path),
  });
  const [pending, setPending] = useState(false);
  return (
    <Overlay
      title={`Site access for ${text(user.name)}`}
      subtitle={text(user.email)}
      onClose={() => {
        if (!pending) onClose();
      }}
    >
      <QueryState
        pending={catalog.isPending || access.isPending}
        error={catalog.error || access.error}
        retry={() => void Promise.all([catalog.refetch(), access.refetch()])}
      >
        {catalog.data && access.data && (
          <ScopeForm
            original={access.data}
            catalog={catalog.data}
            readOnly={readOnly}
            pending={pending}
            onClose={onClose}
            onSave={async (scope, idempotencyKey) => {
              setPending(true);
              try {
                const saved = await request<UserSiteAccess>(path, scope, idempotencyKey);
                qc.setQueryData(queryKey, saved);
                onSaved();
              } finally {
                setPending(false);
              }
            }}
          />
        )}
      </QueryState>
    </Overlay>
  );
}

function ScopeForm({
  original,
  catalog,
  readOnly,
  pending,
  onClose,
  onSave,
}: {
  original: UserSiteAccess;
  catalog: SiteCatalog;
  readOnly: boolean;
  pending: boolean;
  onClose: () => void;
  onSave: (scope: UserSiteAccess, idempotencyKey: string) => Promise<void>;
}) {
  const [scope, setScope] = useState(original);
  const [error, setError] = useState('');
  const previous = useRef<{ body: string; key: string }>(undefined);
  const blocked = readOnly || pending;
  function toggle(field: 'siteIds' | 'warehouseIds', id: string, checked: boolean) {
    setScope((current) => ({
      ...current,
      [field]: checked ? [...current[field], id] : current[field].filter((value) => value !== id),
    }));
  }
  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    if (blocked) return;
    setError('');
    const payload = scope.restricted ? scope : { restricted: false, siteIds: [], warehouseIds: [] };
    const body = JSON.stringify(payload);
    if (previous.current?.body !== body) previous.current = { body, key: crypto.randomUUID() };
    try {
      await onSave(payload, previous.current.key);
    } catch (error) {
      setError((error as Error).message);
    }
  }
  const hasGrants = scope.siteIds.length > 0 || scope.warehouseIds.length > 0;
  return (
    <form onSubmit={submit}>
      <div className="adm-dialog-body">
        <label className="field">
          <span>Access mode</span>
          <select
            disabled={blocked}
            value={scope.restricted ? 'restricted' : 'unrestricted'}
            onChange={(e) =>
              setScope((current) => ({ ...current, restricted: e.target.value === 'restricted' }))
            }
          >
            <option value="unrestricted">Unrestricted</option>
            <option value="restricted">Restricted</option>
          </select>
        </label>
        {scope.restricted ? (
          <>
            <p className="adm-muted">
              Grant an entire site or select individual warehouses. The user’s role still governs their
              actions.
            </p>
            {catalog.sites.map((site) => (
              <fieldset className="site-grant-group" key={site.id} disabled={blocked}>
                <legend>{site.name}</legend>
                <label>
                  <input
                    type="checkbox"
                    checked={scope.siteIds.includes(site.id)}
                    onChange={(e) => toggle('siteIds', site.id, e.target.checked)}
                  />
                  All warehouses at this site
                </label>
                {catalog.warehouses
                  .filter((w) => w.siteId === site.id)
                  .map((w) => (
                    <label className="site-individual-grant" key={w.id}>
                      <input
                        type="checkbox"
                        checked={scope.warehouseIds.includes(w.id)}
                        onChange={(e) => toggle('warehouseIds', w.id, e.target.checked)}
                      />
                      <span>
                        {w.name}
                        {!w.active && <small>Inactive</small>}
                        {scope.siteIds.includes(site.id) && <small>Included by site</small>}
                      </span>
                    </label>
                  ))}
              </fieldset>
            ))}
            {!hasGrants && (
              <p className="adm-note warning" role="status">
                This user will have access to no warehouses.
              </p>
            )}
          </>
        ) : (
          <p className="adm-muted">
            This user can access the company’s sites and warehouses as allowed by their role.
          </p>
        )}
        {readOnly && <p className="adm-note">{READ_ONLY_HINT}</p>}
        {error && (
          <div className="form-error" role="alert">
            {error}
          </div>
        )}
      </div>
      <div className="dialog-footer">
        <button type="button" className="button secondary" onClick={onClose} disabled={pending}>
          Cancel
        </button>
        <button className="button primary" disabled={blocked}>
          {pending && <LoaderCircle className="spin" size={15} />} Save site access
        </button>
      </div>
    </form>
  );
}
