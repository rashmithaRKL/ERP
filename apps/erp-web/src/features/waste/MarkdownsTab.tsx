import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { Pencil, Plus } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Empty, LookupPicker, Overlay } from '../../components';
import { fmt, money, text } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import { QueryState } from '../inventory/shared';
import { KINDS, SHOP, useHints, useItemCategories, useRules, useWasteCommand } from './api';
import type { MarkdownRule } from './api';
import { useLocale } from '../i18n/LocaleProvider';
import type { Translate } from '../i18n/LocaleProvider';
import { englishText } from '../i18n/catalog';

export const Pill = ({ tone = 'gray', children }: { tone?: string; children: string }) => (
  <span className={`badge ${tone}`}>
    <i />
    {children}
  </span>
);

/** When a rule applies, in words: "18:00 to 21:30", "from 18:00", "all day, 1 more day". */
export function ruleWindow(
  rule: Pick<MarkdownRule, 'kind' | 'starts_at' | 'ends_at' | 'extra_days'>,
  t: Translate = englishText,
) {
  const window = rule.starts_at
    ? rule.ends_at
      ? t('{from} to {to}', { from: rule.starts_at, to: rule.ends_at })
      : t('from {time}', { time: rule.starts_at })
    : rule.ends_at
      ? t('until {time}', { time: rule.ends_at })
      : t('all day');
  if (rule.kind !== 'DAY_OLD') return window;
  const days = rule.extra_days ?? 1;
  return days === 1
    ? t('{window}, 1 more day', { window })
    : t('{window}, {count} more days', { window, count: days });
}

/**
 * The Markdowns tab of `/waste`: the owner's markdown rules (evening and day-old, per product or category), what they
 * gave at the till this week, and the "consider a markdown" hints of the evening. The till applies the rules by
 * itself, online and offline, as a visible line discount within the cashier's limit.
 */
export function MarkdownsTab() {
  const { t } = useLocale();
  const { can, user } = useWorkspace();
  const rules = useRules();
  const shop = can(...SHOP);
  const hints = useHints(shop);
  const [editing, setEditing] = useState<MarkdownRule | 'new' | null>(null);
  const admin = user.role === 'ADMIN';
  return (
    <div className="waste-tab">
      {shop && (
        <section className="bake-section">
          <h3>
            {t('Consider a markdown')}
            <small>
              {hints.data && !hints.data.active
                ? t('Hints start at {time}.', { time: hints.data.from })
                : t('More on the shelf than this weekday usually sells after now.')}
            </small>
          </h3>
          <QueryState pending={hints.isPending} error={hints.error} retry={() => void hints.refetch()}>
            {hints.data &&
              (hints.data.items.length === 0 ? (
                <p className="bake-note">{t('Nothing to mark down now.')}</p>
              ) : (
                <ul className="waste-hints">
                  {hints.data.items.map((h) => (
                    <li key={h.item_id}>
                      <strong>{h.name}</strong>
                      <span>
                        {t('{stock} {unit} on the shelf, about {expected} usually sell after now', {
                          stock: fmt(h.stock, 1),
                          unit: h.uom,
                          expected: fmt(h.expected, 1),
                        })}
                      </span>
                      <span>
                        {h.rule ? (
                          <Pill tone={h.rule_active ? 'green' : 'amber'}>
                            {h.rule_active
                              ? t('{rule} applies now', { rule: h.rule })
                              : t('{rule} (not yet)', { rule: h.rule })}
                          </Pill>
                        ) : (
                          <Pill tone="amber">{t('No evening rule')}</Pill>
                        )}
                      </span>
                    </li>
                  ))}
                </ul>
              ))}
          </QueryState>
        </section>
      )}
      <section className="bake-section">
        <h3>
          {t('Rules')}
          <small>
            {t("A product's own rule beats its category's. The cashier sees the markdown on the line.")}
          </small>
        </h3>
        <QueryState pending={rules.isPending} error={rules.error} retry={() => void rules.refetch()}>
          {rules.data && (
            <>
              <p className="bake-note">
                {Number(rules.data.given.lines) === 1
                  ? t('Last 7 days at the till: {amount} given on 1 line ({units} units).', {
                      amount: money(rules.data.given.amount),
                      units: fmt(rules.data.given.units, 1),
                    })
                  : t('Last 7 days at the till: {amount} given on {lines} lines ({units} units).', {
                      amount: money(rules.data.given.amount),
                      lines: fmt(rules.data.given.lines),
                      units: fmt(rules.data.given.units, 1),
                    })}
              </p>
              {rules.data.items.length === 0 ? (
                <Empty
                  title={t('No markdown rules')}
                  body={t(
                    "Add an evening markdown for bread and short eats, or a day-old price for yesterday's cakes.",
                  )}
                />
              ) : (
                <ul className="waste-rules">
                  {rules.data.items.map((r) => (
                    <li key={r.id} className={r.active ? undefined : 'waste-off'}>
                      <span>
                        <strong>{r.name}</strong>
                        <small>
                          {KINDS[r.kind] ? t(KINDS[r.kind]) : r.kind} ·{' '}
                          {r.item_name ?? r.category_name ?? '—'}
                          {r.category_name && !r.item_name && ` (${t('category')})`} · {ruleWindow(r, t)}
                        </small>
                      </span>
                      <span className="n">−{fmt(r.percent, 0)}%</span>
                      <span>
                        {r.active ? <Pill tone="green">{t('Active')}</Pill> : <Pill>{t('Off')}</Pill>}
                      </span>
                      {admin && (
                        <button
                          type="button"
                          className="icon-button"
                          aria-label={t('Edit {name}', { name: r.name })}
                          onClick={() => setEditing(r)}
                        >
                          <Pencil size={14} />
                        </button>
                      )}
                    </li>
                  ))}
                </ul>
              )}
              {admin && (
                <button type="button" className="button secondary" onClick={() => setEditing('new')}>
                  <Plus size={15} />
                  {t('Add a rule')}
                </button>
              )}
            </>
          )}
        </QueryState>
      </section>
      {editing && <RuleDialog rule={editing === 'new' ? null : editing} onClose={() => setEditing(null)} />}
    </div>
  );
}

function RuleDialog({ rule, onClose }: { rule: MarkdownRule | null; onClose: () => void }) {
  const { t } = useLocale();
  const { run, busy } = useWasteCommand();
  const categories = useItemCategories();
  const key = useRef(newRequestKey());
  const [kind, setKind] = useState(rule?.kind ?? 'EVENING');
  const [target, setTarget] = useState(rule?.item_id ? 'item' : 'category');
  const [itemId, setItemId] = useState(rule?.item_id ?? '');
  const [error, setError] = useState('');
  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const form = new FormData(e.currentTarget);
    const v = (name: string) => text(form.get(name)).trim();
    try {
      await run(
        rule ? `/waste/markdowns/${rule.id}` : '/waste/markdowns',
        {
          name: v('name'),
          kind,
          itemId: target === 'item' ? itemId || null : null,
          categoryId: target === 'category' ? v('categoryId') || null : null,
          percent: v('percent'),
          startsAt: v('startsAt') || null,
          endsAt: v('endsAt') || null,
          extraDays: kind === 'DAY_OLD' ? Number(v('extraDays') || '1') : null,
          active: form.get('active') === 'on',
          version: rule?.version ?? null,
        },
        t('Markdown rule saved.'),
        key.current,
      );
      onClose();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Overlay
      title={rule ? rule.name : t('Add a markdown rule')}
      subtitle={t(
        'Evening: from a time of day. Day-old: the leftovers marked down at close sell on at this price.',
      )}
      onClose={() => !busy && onClose()}
    >
      <form onSubmit={submit}>
        <fieldset className="bake-dialog waste-dialog" disabled={busy}>
          <label className="field">
            <span>{t('Name')}</span>
            <input name="name" required maxLength={60} defaultValue={rule?.name ?? ''} />
          </label>
          <label className="field">
            <span>{t('Kind')}</span>
            <select value={kind} onChange={(e) => setKind(e.target.value as MarkdownRule['kind'])}>
              <option value="EVENING">{t('Evening (from a time)')}</option>
              <option value="DAY_OLD">{t('Day-old (carried over)')}</option>
            </select>
          </label>
          <label className="field">
            <span>{t('Applies to')}</span>
            <select value={target} onChange={(e) => setTarget(e.target.value)}>
              <option value="category">{t('A category')}</option>
              <option value="item">{t('One product')}</option>
            </select>
          </label>
          {target === 'category' ? (
            <label className="field">
              <span>{t('Category')}</span>
              <select name="categoryId" required defaultValue={rule?.category_id ?? ''}>
                <option value="">{t('Choose…')}</option>
                {(categories.data?.items ?? []).map((c) => (
                  <option key={c.id} value={c.id}>
                    {text(c.name)}
                  </option>
                ))}
              </select>
            </label>
          ) : (
            <label className="field">
              <span>{t('Product')}</span>
              <LookupPicker
                kind="items"
                label={t('Product')}
                noun="products"
                value={itemId}
                onChange={(id) => setItemId(id)}
                required
                placeholder={t('Choose a product…')}
                known={
                  rule?.item_id ? [{ id: rule.item_id, sku: rule.sku, name: rule.item_name }] : undefined
                }
              />
            </label>
          )}
          <label className="field">
            <span>{t('Markdown %')}</span>
            <input
              name="percent"
              inputMode="decimal"
              required
              defaultValue={rule ? text(Number(rule.percent)) : '30'}
            />
          </label>
          <label className="field">
            <span>{t('From')}</span>
            <input
              name="startsAt"
              type="time"
              required={kind === 'EVENING'}
              defaultValue={rule?.starts_at ?? (kind === 'EVENING' ? '18:00' : '')}
            />
          </label>
          <label className="field">
            <span>{t('Until (blank: close)')}</span>
            <input name="endsAt" type="time" defaultValue={rule?.ends_at ?? ''} />
          </label>
          {kind === 'DAY_OLD' && (
            <label className="field">
              <span>{t('More days on sale')}</span>
              <input name="extraDays" type="number" min={1} max={3} defaultValue={rule?.extra_days ?? 1} />
            </label>
          )}
          <label className="field bake-check">
            <input name="active" type="checkbox" defaultChecked={rule?.active ?? true} />
            {t('Active')}
          </label>
          {error && (
            <div className="form-error" role="alert">
              {error}
            </div>
          )}
        </fieldset>
        <div className="dialog-footer">
          <button type="button" className="button secondary" onClick={onClose} disabled={busy}>
            {t('Cancel')}
          </button>
          <button className="button primary" disabled={busy}>
            {t('Save rule')}
          </button>
        </div>
      </form>
    </Overlay>
  );
}
