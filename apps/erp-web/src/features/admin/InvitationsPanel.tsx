import { useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Copy, LoaderCircle, MailPlus } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Overlay, selectField, Table } from '../../components';
import type { Row } from '../../lib/api';
import { request } from '../../lib/api';
import { text } from '../../lib/format';
import { activationUrl } from '../activation/activation';
import { dateTime, ROLE_LABELS, ROLES } from './api';
import { QueryState, Tone } from './shared';

/** An invitation as `GET /api/admin/invitations` lists it; `link` only on the answer that issued it, when not e-mailed. */
export type Invitation = Row & { link?: string };

const STATUS_TONE: Record<string, 'green' | 'amber' | 'gray'> = {
  OPEN: 'amber',
  ACCEPTED: 'green',
  EXPIRED: 'gray',
  REVOKED: 'gray',
};

/** The absolute link of a handed-over invitation, or null when it would leave this origin. */
export function invitationLink(invitation: Pick<Invitation, 'link'>, origin: string): string | null {
  return invitation.link ? activationUrl(invitation.link, origin) : null;
}

/**
 * V129 (MB-2b): invite someone by e-mail with a role; they set their own password (or, with an existing sign-in,
 * add this workspace to it). Without e-mail set up the administrator receives the link once, to hand over.
 */
export function InvitationsPanel({ readOnly }: { readOnly: boolean }) {
  const { openForm, notify } = useWorkspace();
  const qc = useQueryClient();
  const invitations = useQuery({
    queryKey: ['admin', 'invitations'],
    queryFn: () => request<Invitation[]>('/admin/invitations'),
  });
  const [handover, setHandover] = useState<Invitation>();
  const [busy, setBusy] = useState('');
  const refresh = () => qc.invalidateQueries({ queryKey: ['admin', 'invitations'] });

  function issued(result: Invitation) {
    void refresh();
    if (result.link) setHandover(result);
    else notify(`Invitation e-mailed to ${text(result.email)}.`);
  }

  function invite() {
    openForm({
      title: 'Invite by e-mail',
      description:
        'They receive a link to choose their own password; if the address already signs in to another workspace, the link adds this one to it. The link works once and expires after 7 days.',
      submit: 'Send invitation',
      fields: [
        { name: 'email', label: 'Work email', type: 'email' },
        { name: 'name', label: 'Name (optional)', optional: true },
        selectField(
          'role',
          'Role',
          ROLES.map((role) => ({ value: role, label: ROLE_LABELS[role] })),
        ),
      ],
      run: async (values, key) => issued(await request<Invitation>('/admin/invitations', values, key)),
    });
  }

  async function act(invitation: Invitation, action: 'resend' | 'revoke') {
    setBusy(`${action}:${invitation.id}`);
    try {
      const result = await request<Invitation>(`/admin/invitations/${invitation.id}/${action}`, {});
      if (action === 'resend') issued(result);
      else {
        notify('Invitation withdrawn; its link no longer works.');
        void refresh();
      }
    } catch (error) {
      notify((error as Error).message);
    } finally {
      setBusy('');
    }
  }

  const rows = invitations.data ?? [];
  return (
    <section className="adm-invitations" aria-label="Invitations">
      <div className="adm-toolbar">
        <h3>Invitations</h3>
        <button className="button secondary small" onClick={invite} disabled={readOnly}>
          <MailPlus size={14} />
          Invite by e-mail
        </button>
      </div>
      <QueryState
        pending={invitations.isPending}
        error={invitations.error}
        retry={() => invitations.refetch()}
      >
        {rows.length === 0 ? (
          <p className="muted">No invitations yet.</p>
        ) : (
          <Table
            rows={rows}
            compact
            pageSize={Math.max(rows.length, 1)}
            columns={[
              {
                label: 'Invited',
                render: (r) => (
                  <div className="cell-stack">
                    <strong>{text(r.name) || text(r.email)}</strong>
                    <span>{text(r.email)}</span>
                  </div>
                ),
              },
              { label: 'Role', render: (r) => ROLE_LABELS[text(r.role)] ?? text(r.role) },
              {
                label: 'Status',
                render: (r) => <Tone tone={STATUS_TONE[text(r.status)] ?? 'amber'}>{text(r.status)}</Tone>,
              },
              {
                label: 'Sent',
                render: (r) =>
                  `${dateTime(r.created_at)} · ${r.delivery === 'EMAIL' ? 'e-mailed' : 'link handed over'}`,
              },
              { label: 'Expires', render: (r) => dateTime(r.expires_at) },
              {
                label: '',
                render: (r) =>
                  r.status === 'ACCEPTED' ? null : (
                    <div className="adm-buttons">
                      <button
                        className="button secondary small"
                        disabled={!!busy || readOnly}
                        onClick={() => void act(r, 'resend')}
                      >
                        {busy === `resend:${r.id}` && <LoaderCircle className="spin" size={13} />}
                        Send again
                      </button>
                      {r.status === 'OPEN' && (
                        <button
                          className="button danger-ghost small"
                          disabled={!!busy || readOnly}
                          onClick={() => void act(r, 'revoke')}
                        >
                          {busy === `revoke:${r.id}` && <LoaderCircle className="spin" size={13} />}
                          Withdraw
                        </button>
                      )}
                    </div>
                  ),
              },
            ]}
          />
        )}
      </QueryState>
      {handover && <HandOver invitation={handover} onClose={() => setHandover(undefined)} />}
    </section>
  );
}

/** Shows a handed-over invitation link once (e-mail is not set up): the server keeps only its hash. */
function HandOver({ invitation, onClose }: { invitation: Invitation; onClose: () => void }) {
  const [copied, setCopied] = useState('');
  const link = invitationLink(invitation, window.location.origin);
  return (
    <Overlay title="Invitation link" subtitle={text(invitation.email)} onClose={onClose}>
      <div className="drawer-body">
        <p>
          E-mail is not set up for this workspace, so give this link to {text(invitation.email)} yourself,
          through a separate channel such as a phone message. It works once, expires after 7 days, and is not
          shown again.
        </p>
        {link && (
          <label className="field">
            <span>Invitation link</span>
            <input
              value={link}
              readOnly
              autoComplete="off"
              spellCheck={false}
              onFocus={(event) => event.currentTarget.select()}
            />
          </label>
        )}
        <div className="adm-buttons">
          <button
            type="button"
            className="button secondary small"
            disabled={!link}
            onClick={async () => {
              try {
                await navigator.clipboard.writeText(link ?? '');
                setCopied('Link copied.');
              } catch {
                setCopied('Select and copy the link from the field.');
              }
            }}
          >
            <Copy size={13} />
            Copy link
          </button>
          {copied && <span role="status">{copied}</span>}
        </div>
      </div>
      <div className="dialog-footer">
        <button type="button" className="button primary" onClick={onClose}>
          Done
        </button>
      </div>
    </Overlay>
  );
}
