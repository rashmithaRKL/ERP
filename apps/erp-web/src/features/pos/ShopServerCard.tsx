import { useState } from 'react';
import { Copy, Server } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Overlay } from '../../components/Overlay';
import { request } from '../../lib/api';
import { fmt, text } from '../../lib/format';
import { ago } from '../backups/backupStatus';
import { BACK_OFFICE, usePosRefresh } from './api';
import { PosDialog, ReasonDialog, str } from './shared';
import { clock, statusBadge, syncText, useShopServer, useShopServers } from './shopServers';
import type { ShopServer } from './shopServers';
import './pos-shop.css';

export type Action =
  | { type: 'create' }
  | { type: 'code'; server: ShopServer; code: string }
  | { type: 'new-code' | 'revoke' | 'detail'; server: ShopServer };

/**
 * V126 Shop servers card in Registers & payments: each shop PC paired with a site, its status, queue and last sync.
 * Administrators add one (the pairing code is shown once), issue a new code before pairing, and revoke.
 */
export function ShopServersCard() {
  const { can, notify } = useWorkspace();
  const allowed = can(...BACK_OFFICE);
  const admin = can();
  const servers = useShopServers(allowed);
  const [action, setAction] = useState<Action | null>(null);
  const refresh = usePosRefresh();
  if (!allowed) return null;
  const now = new Date();
  return (
    <div className="panel pos-config-card">
      <header className="panel-heading pos-config-head">
        <h3>Shop servers</h3>
        <span className="pos-spacer" />
        {admin && servers.data && (
          <button className="button primary" onClick={() => setAction({ type: 'create' })}>
            Add shop server
          </button>
        )}
        <p>
          A PC in the shop running the shop-server install. The tills keep selling through it when the
          internet drops, and it forwards their sales in order when the cloud is back.
        </p>
      </header>
      {servers.isPending && <p role="status">Loading shop servers…</p>}
      {servers.isError && (
        <p role="alert" className="form-error">
          Shop servers could not be loaded: {servers.error.message}
        </p>
      )}
      {servers.data && !servers.data.items.length && (
        <p className="pos-muted pos-shop-empty">
          No shop server yet. The tills work with the cloud directly.
        </p>
      )}
      {servers.data && servers.data.items.length > 0 && (
        <ShopServerList items={servers.data.items} admin={admin} now={now} onAction={setAction} />
      )}
      {action?.type === 'create' && (
        <CreateDialog
          onClose={() => setAction(null)}
          onCreated={(server) => {
            void refresh();
            if (server.pairing_code) setAction({ type: 'code', server, code: server.pairing_code });
            else {
              setAction(null);
              notify(`${server.name} added. Issue a new pairing code to pair it.`);
            }
          }}
        />
      )}
      {action?.type === 'new-code' && (
        <PosDialog
          title="New pairing code"
          subtitle={action.server.name}
          submit="Issue code"
          closeOnSuccess={false}
          onClose={() => setAction(null)}
          run={async (_form, key) => {
            const server = await request<ShopServer>(
              `/pos/shop-servers/${action.server.id}/pairing-code`,
              {},
              key,
            );
            void refresh();
            if (server.pairing_code) setAction({ type: 'code', server, code: server.pairing_code });
            else setAction(null);
          }}
        >
          <p>The earlier code stops working. The new one is valid for 24 hours and is shown once.</p>
        </PosDialog>
      )}
      {action?.type === 'code' && (
        <PairingCodeDialog server={action.server} code={action.code} onClose={() => setAction(null)} />
      )}
      {action?.type === 'revoke' && (
        <ReasonDialog
          title={`Revoke ${action.server.name}`}
          subtitle="Its credential stops working at once and it can no longer sync. Sales it still holds stay in its queue backup."
          submit="Revoke"
          onClose={() => setAction(null)}
          run={async (reason, key) => {
            await request(`/pos/shop-servers/${action.server.id}/revoke`, { reason }, key);
            await refresh();
            notify(`${action.server.name} revoked.`);
          }}
        />
      )}
      {action?.type === 'detail' && <SyncHistory server={action.server} onClose={() => setAction(null)} />}
    </div>
  );
}

/** The shop servers with their status, queue and last sync; actions for administrators. */
export function ShopServerList({
  items,
  admin,
  now,
  onAction,
}: {
  items: ShopServer[];
  admin: boolean;
  now: Date;
  onAction: (action: Action) => void;
}) {
  return (
    <ul className="pos-shop-list">
      {items.map((row) => {
        const badge = statusBadge(row, now);
        return (
          <li key={row.id} className={row.status === 'REVOKED' ? 'revoked' : ''}>
            <div className="pos-shop-title">
              <Server size={16} aria-hidden />
              <strong>{row.name}</strong>
              <span className="pos-muted">{row.site_name}</span>
              <span className={`badge ${badge.tone}`}>
                <i />
                {badge.label}
              </span>
              {row.update_required && (
                <span className="badge amber">
                  <i />
                  Update shop server
                </span>
              )}
            </div>
            <dl>
              {row.status === 'PAIRED' && (
                <>
                  <dt>Computer</dt>
                  <dd>
                    {text(row.paired_host) || '—'} · version {text(row.version) || '—'}
                    {row.last_address ? ` · ${row.last_address}` : ''}
                  </dd>
                  <dt>Waiting</dt>
                  <dd>
                    {row.queue_length
                      ? `${fmt(row.queue_length)} offline ${row.queue_length === 1 ? 'sale' : 'sales'} waiting to sync`
                      : 'Nothing waiting'}
                  </dd>
                  <dt>Last sync</dt>
                  <dd>
                    {syncText(row.last_sync)}
                    {row.last_sync?.finished_at ? ` · ${ago(row.last_sync.finished_at, now)}` : ''}
                  </dd>
                </>
              )}
              {row.status === 'PENDING' && (
                <>
                  <dt>Pairing</dt>
                  <dd>
                    Code valid until {clock(row.pairing_expires_at)}; enter it in the shop-server installer.
                  </dd>
                </>
              )}
              {row.status === 'REVOKED' && (
                <>
                  <dt>Revoked</dt>
                  <dd>
                    {ago(row.revoked_at, now)} · {text(row.revoke_reason)}
                  </dd>
                </>
              )}
            </dl>
            <div className="pos-shop-actions">
              <button
                className="button secondary small"
                onClick={() => onAction({ type: 'detail', server: row })}
              >
                Sync history
              </button>
              {admin && row.status === 'PENDING' && (
                <button
                  className="button secondary small"
                  onClick={() => onAction({ type: 'new-code', server: row })}
                >
                  New pairing code
                </button>
              )}
              {admin && row.status !== 'REVOKED' && (
                <button
                  className="button secondary small danger"
                  onClick={() => onAction({ type: 'revoke', server: row })}
                >
                  Revoke
                </button>
              )}
            </div>
          </li>
        );
      })}
    </ul>
  );
}

function CreateDialog({
  onClose,
  onCreated,
}: {
  onClose: () => void;
  onCreated: (server: ShopServer) => void;
}) {
  const { data } = useWorkspace();
  const sites = data?.factories ?? [];
  return (
    <PosDialog
      title="Add shop server"
      subtitle="One per site. You get a one-time pairing code for the installer."
      submit="Add and get pairing code"
      closeOnSuccess={false}
      onClose={onClose}
      run={async (form, key) =>
        onCreated(
          await request<ShopServer>(
            '/pos/shop-servers',
            { name: str(form, 'name'), siteId: str(form, 'siteId') },
            key,
          ),
        )
      }
    >
      <label>
        Name
        <input name="name" required maxLength={80} defaultValue="Front shop server" autoComplete="off" />
      </label>
      <label>
        Site
        <select name="siteId" required defaultValue={text(sites[0]?.id)}>
          {sites.map((site) => (
            <option key={text(site.id)} value={text(site.id)}>
              {text(site.name)}
            </option>
          ))}
        </select>
      </label>
    </PosDialog>
  );
}

function PairingCodeDialog({
  server,
  code,
  onClose,
}: {
  server: ShopServer;
  code: string;
  onClose: () => void;
}) {
  const [copied, setCopied] = useState(false);
  return (
    <Overlay title="Pairing code" subtitle={server.name} onClose={onClose}>
      <div className="pos-form pos-shop-code">
        <p>
          Enter this code in the shop-server installer on the shop PC ("Install as shop server"). It works
          once, within 24 hours, and is not shown again.
        </p>
        <code aria-label="Pairing code">{code}</code>
        <ol>
          <li>Run the installer on the shop PC and choose "Install as shop server".</li>
          <li>Enter this workspace's address and the code.</li>
          <li>Open the shop server's address on each till instead of the cloud address.</li>
        </ol>
      </div>
      <div className="dialog-footer">
        <button
          type="button"
          className="button secondary"
          onClick={() => {
            void navigator.clipboard?.writeText(code).then(() => setCopied(true));
          }}
        >
          <Copy size={15} aria-hidden /> {copied ? 'Copied' : 'Copy code'}
        </button>
        <button type="button" className="button primary" onClick={onClose}>
          Done
        </button>
      </div>
    </Overlay>
  );
}

function SyncHistory({ server, onClose }: { server: ShopServer; onClose: () => void }) {
  const detail = useShopServer(server.id);
  return (
    <Overlay title="Sync history" subtitle={server.name} wide onClose={onClose}>
      {detail.isPending && <p role="status">Loading…</p>}
      {detail.isError && <p role="alert">{detail.error.message}</p>}
      {detail.data && (
        <div className="pos-shop-history">
          {!detail.data.syncs.length && <p className="pos-muted">No offline sales forwarded yet.</p>}
          {detail.data.syncs.length > 0 && (
            <div className="table-wrap">
              <table className="table">
                <thead>
                  <tr>
                    <th scope="col">Finished</th>
                    <th scope="col">Outage from</th>
                    <th scope="col">Result</th>
                  </tr>
                </thead>
                <tbody>
                  {detail.data.syncs.map((sync, index) => (
                    <tr key={sync.id ?? index}>
                      <td>
                        {sync.finished_at ? new Date(sync.finished_at).toLocaleString('en-GB') : 'Running'}
                      </td>
                      <td>{sync.offline_since ? clock(sync.offline_since) : '—'}</td>
                      <td>{syncText(sync)}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
          {detail.data.blocks.length > 0 && (
            <>
              <h4>Receipt numbers held</h4>
              <ul>
                {detail.data.blocks.map((block) => (
                  <li key={block.id}>
                    {block.register_name}: {block.receipt_prefix}-O-{block.first_no} to {block.last_no} ·{' '}
                    {block.status.toLowerCase()}
                  </li>
                ))}
              </ul>
            </>
          )}
        </div>
      )}
    </Overlay>
  );
}
