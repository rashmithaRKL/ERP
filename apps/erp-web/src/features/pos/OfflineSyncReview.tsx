import { useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useWorkspace } from '../../app/workspace';
import { request } from '../../lib/api';
import { text } from '../../lib/format';
import { MANAGERS, POS, qs } from './api';
import type { Rec } from './api';
import { Money, ReasonDialog } from './shared';
import { useLocale, type Translate } from '../i18n/LocaleProvider';
import { englishText } from '../i18n/catalog';
import type { ShopText } from '../i18n/shop/keys';

type Review = { items: Rec[]; open: number; blocks: Rec[] };

/** What each conflict means for the manager (V123: the server flags, never drops, an offline sale). */
export const OFFLINE_CONFLICTS: Record<string, ShopText> = {
  PRICE_CHANGED: 'Price changed after the till downloaded it: charged at the till’s price',
  APPROVAL_SKIPPED: 'Would have needed a supervisor approval online',
  ITEM_INACTIVE: 'Item no longer sold at the till',
  METHOD_INACTIVE: 'Payment method switched off since',
  STOCK_SHORT: 'Not enough stock on record: count and adjust the item',
  UNIT_ALREADY_SOLD: 'Unit code already sold elsewhere: another unit was used',
  DEVICE_CLOCK: 'The device clock was far from the server’s',
  REGISTER_INACTIVE: 'Register switched off since',
  SHIFT_CLOSED: 'The shift was counted before the sale arrived',
  NOT_POSTED: 'Could not post',
};

export const conflictText = (conflict: Rec, t: Translate = englishText) =>
  [
    OFFLINE_CONFLICTS[text(conflict.code)] ? t(OFFLINE_CONFLICTS[text(conflict.code)]) : text(conflict.code),
    text(conflict.detail),
  ]
    .filter(Boolean)
    .join(': ');

/**
 * V123: offline sales the server flagged or held. A held sale (its shift was counted, or it could not post) is posted
 * by a manager into its own shift, or closed with a note; a flagged sale already posted and only needs a look.
 */
export function OfflineSyncReview() {
  const { t } = useLocale();
  const { can, notify } = useWorkspace();
  const qc = useQueryClient();
  const [acting, setActing] = useState<{ row: Rec; action: 'post' | 'resolve' } | null>(null);
  const review = useQuery({
    queryKey: [POS, 'offline-review'],
    queryFn: ({ signal }) =>
      request<Review>('/pos/offline/sales' + qs({ status: 'open' }), undefined, undefined, { signal }),
  });
  const manager = can(...MANAGERS);
  const data = review.data;
  if (!data) return null;
  const waiting = data.blocks.reduce(
    (sum, b) => sum + (b.status === 'ACTIVE' ? Number(b.queued ?? 0) : 0),
    0,
  );
  return (
    <section className="pos-offline-review" aria-label={t('Offline sync review')}>
      <header>
        <h3>{t('Offline sync review')}</h3>
        <span>
          {data.open ? t('{count} to review', { count: data.open }) : t('Nothing to review')}
          {waiting
            ? ` · ${t('{count} offline sales waiting to sync on tills (as last reported)', { count: waiting })}`
            : ''}
        </span>
      </header>
      {data.items.length > 0 && (
        <div className="table-wrap">
          <table className="table">
            <thead>
              <tr>
                <th>{t('Offline receipt')}</th>
                <th>{t('Register · shift')}</th>
                <th>{t('Cashier')}</th>
                <th>{t('Sold')}</th>
                <th>{t('Amount')}</th>
                <th>{t('State')}</th>
                <th>{t('Why')}</th>
                {manager && <th aria-label={t('Actions')} />}
              </tr>
            </thead>
            <tbody>
              {data.items.map((row) => (
                <tr key={text(row.id)}>
                  <td>{text(row.number)}</td>
                  <td>
                    {text(row.register_code)} · {text(row.session_number)}
                  </td>
                  <td>{text(row.cashier)}</td>
                  <td>{text(row.sold_at).slice(0, 16).replace('T', ' ')}</td>
                  <td>
                    <Money value={row.total_amount} />
                  </td>
                  <td>
                    {row.status === 'HELD'
                      ? t('Held')
                      : t('Posted as {number}', { number: text(row.sale_number) })}
                  </td>
                  <td>
                    <ul className="pos-offline-conflicts">
                      {((row.conflicts as unknown as Rec[]) ?? []).map((c, index) => (
                        <li key={index}>{conflictText(c, t)}</li>
                      ))}
                    </ul>
                  </td>
                  {manager && (
                    <td className="pos-offline-actions">
                      {row.status === 'HELD' && (
                        <button
                          type="button"
                          className="button secondary small"
                          onClick={() => setActing({ row, action: 'post' })}
                        >
                          {t('Post')}
                        </button>
                      )}
                      <button
                        type="button"
                        className="button secondary small"
                        onClick={() => setActing({ row, action: 'resolve' })}
                      >
                        {row.status === 'HELD' ? t('Close without posting') : t('Mark reviewed')}
                      </button>
                    </td>
                  )}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {data.blocks.length > 0 && (
        <details>
          <summary>{t('Offline receipt numbers reserved by tills')}</summary>
          <div className="table-wrap">
            <table className="table">
              <thead>
                <tr>
                  <th>{t('Register')}</th>
                  <th>{t('Numbers')}</th>
                  <th>{t('Reserved by')}</th>
                  <th>{t('Used (last reported)')}</th>
                  <th>{t('Received')}</th>
                  <th>{t('Waiting on the till')}</th>
                  <th>{t('State')}</th>
                </tr>
              </thead>
              <tbody>
                {data.blocks.map((b) => (
                  <tr key={text(b.id)}>
                    <td>{text(b.register_code)}</td>
                    <td>
                      {text(b.prefix)}
                      {String(b.first_no).padStart(6, '0')} – {String(b.last_no).padStart(6, '0')}
                    </td>
                    <td>{text(b.reserved_by_name)}</td>
                    <td>{b.last_used_no ? String(b.last_used_no).padStart(6, '0') : t('none')}</td>
                    <td>{text(b.received)}</td>
                    <td>{text(b.queued)}</td>
                    <td>{b.status === 'ACTIVE' ? t('In use') : t('Replaced')}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </details>
      )}
      {acting && (
        <ReasonDialog
          title={
            acting.action === 'post'
              ? t('Post offline sale {number}', { number: text(acting.row.number) })
              : t('Close the review of {number}', { number: text(acting.row.number) })
          }
          subtitle={
            acting.action === 'post'
              ? t(
                  'Posts into its own shift. If that shift was counted, its cash settles the counted over on the shift’s date.',
                )
              : acting.row.status === 'HELD'
                ? t(
                    'The sale is not posted. Say what was done instead (for example refunded or entered by hand).',
                  )
                : undefined
          }
          submit={acting.action === 'post' ? t('Post sale') : t('Close review')}
          label={t('Note')}
          optional={acting.action === 'post' || acting.row.status !== 'HELD'}
          onClose={() => setActing(null)}
          run={async (note, key) => {
            await request(
              `/pos/offline/sales/${encodeURIComponent(text(acting.row.id))}/${acting.action}`,
              note ? { note } : {},
              key,
            );
            notify(acting.action === 'post' ? t('Offline sale posted.') : t('Offline sale review closed.'));
            await qc.invalidateQueries({ queryKey: [POS] });
          }}
        />
      )}
    </section>
  );
}
