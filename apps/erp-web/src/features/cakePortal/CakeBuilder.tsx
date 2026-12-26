import { useRef, useState } from 'react';
import type { ReactNode } from 'react';
import { Check, ChevronLeft, ChevronRight, ImagePlus, LoaderCircle, X } from 'lucide-react';
import { newRequestKey } from '../../lib/idempotency';
import { sendRequest } from './api';
import type { PortalProduct, ShopInfo, ShopPage, ShopRef, Submitted } from './api';
import { MAX_PHOTOS, shrinkPhoto } from './photos';
import {
  dayLabel,
  deposit,
  groupsOf,
  messageLength,
  mobile,
  pickupDays,
  quote,
  rupees,
  slots,
  validEmail,
} from './price';
import type { Choice, Group, OptionRow } from './price';
import { LANGUAGES, translate } from './strings';
import type { Key, Language } from './strings';
import './cakePortal.css';

export type T = (key: Key, values?: Record<string, string | number>) => string;
export const translator =
  (language: Language): T =>
  (key, values) =>
    translate(language, key, values);

/** What the customer has chosen so far. `website` is the field people never see (the spam guard). */
export type Draft = {
  productId: string;
  choice: Choice;
  notes: string;
  photos: string[];
  date: string;
  time: string;
  name: string;
  mobile: string;
  email: string;
  website: string;
};

export const EMPTY_DRAFT: Draft = {
  productId: '',
  choice: {},
  notes: '',
  photos: [],
  date: '',
  time: '',
  name: '',
  mobile: '',
  email: '',
  website: '',
};

export const STEPS: Key[] = ['stepCake', 'stepDesign', 'stepPickup', 'stepDetails', 'stepReview'];

const SUBMIT_FIELD: Record<Group, 'size' | 'shape' | 'flavour' | 'filling' | 'icing'> = {
  sizes: 'size',
  shapes: 'shape',
  flavours: 'flavour',
  fillings: 'filling',
  icings: 'icing',
};

/** The price of the draft, and the deposit on it, or null while a choice is missing. */
export function pricing(page: ShopPage, product: PortalProduct | null, choice: Choice) {
  if (!product) return null;
  const priced = quote(product.options, choice, page.message.price, Number(page.message.max));
  if (!priced.quote) return null;
  const total = priced.quote.total;
  const due = deposit(total, page.deposit.kind, page.deposit.percent, page.deposit.fixed);
  return { ...priced.quote, deposit: due, balance: Math.round((total - due) * 100) / 100 };
}

/** Why the customer cannot leave `step` yet, in the page's language, or null. */
export function stepProblem(
  step: number,
  draft: Draft,
  page: ShopPage,
  t: T,
  language: Language,
): string | null {
  const product = page.products.find((p) => p.id === draft.productId) ?? null;
  if (step === 0) return product ? null : t('chooseCake');
  if (!product) return t('chooseCake');
  if (step === 1) {
    for (const group of groupsOf(product.options)) {
      const chosen = draft.choice[group];
      if (!chosen || !product.options[group]?.some((o) => o.code === chosen)) {
        const what = t(group);
        return t('choose', { what: language === 'en' ? what.toLowerCase() : what });
      }
    }
    const max = Number(page.message.max);
    if (messageLength(draft.choice.message) > max)
      return max === 0 ? t('noMessages') : t('messageTooLong', { max });
    return null;
  }
  if (step === 2) {
    if (!draft.date || !pickupDays(page.rules, product.lead_days).includes(draft.date)) return t('chooseDay');
    if (!draft.time || !slots(page.rules, draft.date).includes(draft.time)) return t('chooseTime');
    return null;
  }
  if (step === 3) {
    if (draft.name.trim().length < 2) return t('badName');
    if (!mobile(draft.mobile)) return t('badMobile');
    if (draft.email.trim() && !validEmail(draft.email)) return t('badEmail');
    return null;
  }
  return null;
}

/** The request as the server takes it (`POST /public/cake-portal/requests`). */
export function submission(
  page: ShopPage,
  shop: ShopRef,
  draft: Draft,
  language: Language,
  total: number,
  key: string,
) {
  const choice: Partial<Record<'size' | 'shape' | 'flavour' | 'filling' | 'icing', string>> = {};
  for (const [group, field] of Object.entries(SUBMIT_FIELD) as [Group, keyof typeof choice][])
    if (draft.choice[group]) choice[field] = draft.choice[group];
  return {
    shop,
    ticket: page.ticket,
    website: draft.website,
    productId: draft.productId,
    ...choice,
    message: draft.choice.message?.trim() ?? '',
    notes: draft.notes.trim(),
    pickupDate: draft.date,
    pickupTime: draft.time,
    name: draft.name.trim(),
    mobile: mobile(draft.mobile) ?? draft.mobile,
    email: draft.email.trim(),
    language,
    expectedTotal: total,
    photos: draft.photos,
    key,
  };
}

// ------------------------------------------------------------------ the page around the builder and status

/** The shop's header (logo, name, language switch), the content and the small DexLanka footer. */
export function PortalFrame({
  shop,
  language,
  onLanguage,
  children,
}: {
  shop: ShopInfo | null;
  language: Language;
  onLanguage: (language: Language) => void;
  children: ReactNode;
}) {
  const t = translator(language);
  const color = shop?.color && /^#[0-9a-f]{6}$/i.test(shop.color) ? shop.color : undefined;
  const logo = shop?.logo && /^data:image\/(png|jpeg|webp|svg\+xml);/.test(shop.logo) ? shop.logo : undefined;
  return (
    <div className="cake-portal" lang={language} style={color ? { ['--shop' as string]: color } : undefined}>
      <header className="cake-portal-header">
        {logo && <img className="cake-portal-logo" src={logo} alt="" />}
        <h1>{shop?.name ?? ''}</h1>
        <div className="cake-portal-languages" role="group" aria-label="Language">
          {LANGUAGES.map((l) => (
            <button
              key={l.code}
              type="button"
              lang={l.code}
              aria-pressed={language === l.code}
              onClick={() => onLanguage(l.code)}
            >
              {l.label}
            </button>
          ))}
        </div>
      </header>
      <main className="cake-portal-main">{children}</main>
      <footer className="cake-portal-footer">{t('footer')}</footer>
    </div>
  );
}

// ------------------------------------------------------------------ the builder

/** The five steps of a cake request; the price shows at the bottom as the customer chooses. */
export function CakeBuilder({
  page,
  shop,
  language,
  onSent,
  onStale,
}: {
  page: ShopPage;
  shop: ShopRef;
  language: Language;
  onSent: (sent: Submitted) => void;
  /** The form ticket was refused (an old page): fetch a new one, keeping what the customer entered. */
  onStale: () => void;
}) {
  const t = translator(language);
  const [step, setStep] = useState(0);
  const [draft, setDraft] = useState<Draft>(EMPTY_DRAFT);
  const [problem, setProblem] = useState('');
  const [busy, setBusy] = useState(false);
  const [key, setKey] = useState(() => newRequestKey());
  const top = useRef<HTMLDivElement>(null);
  const product = page.products.find((p) => p.id === draft.productId) ?? null;
  const price = pricing(page, product, draft.choice);
  const update = (patch: Partial<Draft>) => {
    setProblem('');
    setDraft((current) => ({ ...current, ...patch }));
  };

  function go(to: number) {
    setProblem('');
    setStep(to);
    top.current?.scrollIntoView?.({ block: 'start' });
  }
  function next() {
    const found = stepProblem(step, draft, page, t, language);
    if (found) setProblem(found);
    else go(step + 1);
  }
  async function send() {
    for (let s = 0; s < STEPS.length - 1; s++) {
      const found = stepProblem(s, draft, page, t, language);
      if (found) {
        setStep(s);
        setProblem(found);
        return;
      }
    }
    if (!price) return;
    setBusy(true);
    setProblem('');
    try {
      onSent(await sendRequest(submission(page, shop, draft, language, price.total, key)));
    } catch (e) {
      const error = e as Error & { status?: number };
      setProblem(error.message);
      if (error.status === 409 && /out of date/i.test(error.message)) onStale();
      // A refused request can be sent again after a correction: a new retry key for it.
      if (error.status && error.status < 500) setKey(newRequestKey());
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="cake-builder" ref={top}>
      <StepProgress step={step} t={t} />
      {step === 0 && (
        <CakeChoice
          page={page}
          selected={draft.productId}
          t={t}
          language={language}
          onSelect={(id) => update({ productId: id, choice: {}, date: '', time: '' })}
        />
      )}
      {step === 1 && product && (
        <DesignStep page={page} product={product} draft={draft} update={update} t={t} />
      )}
      {step === 2 && product && (
        <PickupStep page={page} product={product} draft={draft} update={update} t={t} language={language} />
      )}
      {step === 3 && <DetailsStep draft={draft} update={update} t={t} />}
      {step === 4 && product && price && (
        <ReviewStep page={page} product={product} draft={draft} price={price} t={t} language={language} />
      )}
      {problem && (
        <p className="cake-problem" role="alert">
          {problem}
        </p>
      )}
      <div className="cake-bar">
        <div className="cake-bar-price" aria-live="polite">
          {price ? (
            <>
              <span>{t('total')}</span> <strong>{rupees(price.total)}</strong>
            </>
          ) : (
            <span>{product ? product.name : t('chooseCake')}</span>
          )}
        </div>
        <div className="cake-bar-actions">
          {step > 0 && (
            <button type="button" className="cake-button ghost" onClick={() => go(step - 1)} disabled={busy}>
              <ChevronLeft size={18} aria-hidden="true" /> {t('back')}
            </button>
          )}
          {step < STEPS.length - 1 ? (
            <button type="button" className="cake-button" onClick={next}>
              {t('next')} <ChevronRight size={18} aria-hidden="true" />
            </button>
          ) : (
            <button type="button" className="cake-button" onClick={() => void send()} disabled={busy}>
              {busy ? <LoaderCircle className="spin" size={18} aria-hidden="true" /> : <Check size={18} />}{' '}
              {busy ? t('sending') : t('send')}
            </button>
          )}
        </div>
      </div>
    </div>
  );
}

export function StepProgress({ step, t }: { step: number; t: T }) {
  return (
    <nav className="cake-steps" aria-label={t('stepOf', { n: step + 1, total: STEPS.length })}>
      <ol>
        {STEPS.map((label, index) => (
          <li
            key={label}
            className={index === step ? 'current' : index < step ? 'done' : undefined}
            aria-current={index === step ? 'step' : undefined}
          >
            <span className="cake-step-dot" aria-hidden="true">
              {index < step ? <Check size={14} /> : index + 1}
            </span>
            <span className="cake-step-label">{t(label)}</span>
          </li>
        ))}
      </ol>
    </nav>
  );
}

function notice(days: number, t: T) {
  return days <= 0 ? t('noticeNone') : days === 1 ? t('noticeOne') : t('notice', { n: days });
}

function cheapest(product: PortalProduct) {
  const prices = (product.options.sizes ?? []).map((s) => Number(s.price ?? 0));
  return prices.length ? Math.min(...prices) : 0;
}

export function CakeChoice({
  page,
  selected,
  t,
  language,
  onSelect,
}: {
  page: ShopPage;
  selected: string;
  t: T;
  language: Language;
  onSelect: (id: string) => void;
}) {
  if (!page.products.length) return <p role="status">{t('noCakes')}</p>;
  return (
    <fieldset className="cake-step">
      <legend>{t('chooseCake')}</legend>
      <div className="cake-products">
        {page.products.map((p) => (
          <label key={p.id} className={`cake-product${selected === p.id ? ' selected' : ''}`}>
            <input
              type="radio"
              name="product"
              value={p.id}
              checked={selected === p.id}
              onChange={() => onSelect(p.id)}
            />
            {p.image ? (
              <img src={p.image} alt="" loading="lazy" />
            ) : (
              <span className="cake-product-blank" aria-hidden="true" />
            )}
            <span className="cake-product-text">
              <strong>{p.name}</strong>
              {p.description && <span>{p.description}</span>}
              <span className="cake-product-meta">
                {t('from', { price: rupees(cheapest(p)) })} · {notice(p.lead_days, t)}
                {p.earliest && ` · ${dayLabel(p.earliest, language)}`}
              </span>
            </span>
          </label>
        ))}
      </div>
    </fieldset>
  );
}

function OptionGroup({
  group,
  rows,
  chosen,
  t,
  onChoose,
}: {
  group: Group;
  rows: OptionRow[];
  chosen: string | undefined;
  t: T;
  onChoose: (code: string) => void;
}) {
  return (
    <fieldset className="cake-options">
      <legend>{t(group)}</legend>
      <div className="cake-option-list">
        {rows.map((o) => {
          const amount = Number(group === 'sizes' ? o.price : o.extra);
          return (
            <label key={o.code} className={`cake-option${chosen === o.code ? ' selected' : ''}`}>
              <input
                type="radio"
                name={group}
                value={o.code}
                checked={chosen === o.code}
                onChange={() => onChoose(o.code)}
              />
              {group === 'icings' && o.colour && (
                <span className="cake-swatch" style={{ background: o.colour }} aria-hidden="true" />
              )}
              <span>{o.label}</span>
              <span className="cake-option-price">
                {group === 'sizes' ? rupees(amount) : amount > 0 ? `+ ${rupees(amount)}` : ''}
              </span>
            </label>
          );
        })}
      </div>
    </fieldset>
  );
}

export function DesignStep({
  page,
  product,
  draft,
  update,
  t,
}: {
  page: ShopPage;
  product: PortalProduct;
  draft: Draft;
  update: (patch: Partial<Draft>) => void;
  t: T;
}) {
  const max = Number(page.message.max);
  const used = messageLength(draft.choice.message);
  const [preparing, setPreparing] = useState(false);
  const [photoProblem, setPhotoProblem] = useState('');
  async function addPhotos(files: FileList | null) {
    if (!files?.length) return;
    setPhotoProblem('');
    setPreparing(true);
    const added: string[] = [];
    try {
      for (const file of Array.from(files).slice(0, MAX_PHOTOS - draft.photos.length)) {
        try {
          added.push(await shrinkPhoto(file));
        } catch {
          setPhotoProblem(t('photoProblem'));
        }
      }
    } finally {
      setPreparing(false);
      if (added.length) update({ photos: [...draft.photos, ...added].slice(0, MAX_PHOTOS) });
    }
  }
  return (
    <div className="cake-step">
      <h2>{product.name}</h2>
      {groupsOf(product.options).map((group) => (
        <OptionGroup
          key={group}
          group={group}
          rows={product.options[group] ?? []}
          chosen={draft.choice[group]}
          t={t}
          onChoose={(code) => update({ choice: { ...draft.choice, [group]: code } })}
        />
      ))}
      {max > 0 ? (
        <label className="cake-field">
          {t('message')}
          <input
            value={draft.choice.message ?? ''}
            maxLength={max * 2}
            onChange={(e) => update({ choice: { ...draft.choice, message: e.target.value } })}
            aria-describedby="cake-message-hint"
          />
          <span id="cake-message-hint" className={`cake-hint${used > max ? ' over' : ''}`}>
            {t('messageHint', { used, max })}
            {Number(page.message.price) > 0 &&
              ` · ${t('messagePrice', { price: rupees(page.message.price) })}`}
          </span>
        </label>
      ) : (
        <p className="cake-hint">{t('noMessages')}</p>
      )}
      <div className="cake-field">
        <span>{t('photos')}</span>
        <span className="cake-hint">{t('photosHint')}</span>
        <div className="cake-photos">
          {draft.photos.map((photo, index) => (
            <figure key={index} className="cake-photo">
              <img src={photo} alt="" />
              <button
                type="button"
                aria-label={t('removePhoto', { n: index + 1 })}
                onClick={() => update({ photos: draft.photos.filter((_, i) => i !== index) })}
              >
                <X size={16} />
              </button>
            </figure>
          ))}
          {draft.photos.length < MAX_PHOTOS && (
            <label className="cake-photo-add">
              {preparing ? <LoaderCircle className="spin" size={22} /> : <ImagePlus size={22} />}
              <span>{preparing ? t('preparing') : t('addPhoto')}</span>
              <input
                type="file"
                accept="image/jpeg,image/png,image/webp,image/heic"
                multiple
                disabled={preparing}
                onChange={(e) => {
                  void addPhotos(e.target.files);
                  e.target.value = '';
                }}
              />
            </label>
          )}
        </div>
        {photoProblem && <span className="cake-hint over">{photoProblem}</span>}
      </div>
      <label className="cake-field">
        {t('notes')}
        <textarea
          value={draft.notes}
          maxLength={400}
          rows={3}
          onChange={(e) => update({ notes: e.target.value })}
        />
      </label>
    </div>
  );
}

export function PickupStep({
  page,
  product,
  draft,
  update,
  t,
  language,
}: {
  page: ShopPage;
  product: PortalProduct;
  draft: Draft;
  update: (patch: Partial<Draft>) => void;
  t: T;
  language: Language;
}) {
  const days = pickupDays(page.rules, product.lead_days);
  const times = draft.date ? slots(page.rules, draft.date) : [];
  if (!days.length) return <p role="status">{t('noDays')}</p>;
  return (
    <div className="cake-step">
      <h2>{t('stepPickup')}</h2>
      <label className="cake-field">
        {t('pickupDate')}
        <select value={draft.date} onChange={(e) => update({ date: e.target.value, time: '' })}>
          <option value="">{t('chooseDay')}</option>
          {days.map((d) => (
            <option key={d} value={d}>
              {dayLabel(d, language)}
            </option>
          ))}
        </select>
      </label>
      <label className="cake-field">
        {t('pickupTime')}
        <select value={draft.time} disabled={!draft.date} onChange={(e) => update({ time: e.target.value })}>
          <option value="">{t('chooseTime')}</option>
          {times.map((time) => (
            <option key={time} value={time}>
              {time}
            </option>
          ))}
        </select>
      </label>
      <p className="cake-hint">{notice(product.lead_days, t)}</p>
    </div>
  );
}

export function DetailsStep({
  draft,
  update,
  t,
}: {
  draft: Draft;
  update: (patch: Partial<Draft>) => void;
  t: T;
}) {
  return (
    <div className="cake-step">
      <h2>{t('stepDetails')}</h2>
      <label className="cake-field">
        {t('name')}
        <input
          value={draft.name}
          autoComplete="name"
          maxLength={80}
          onChange={(e) => update({ name: e.target.value })}
        />
      </label>
      <label className="cake-field">
        {t('mobile')}
        <input
          value={draft.mobile}
          type="tel"
          inputMode="tel"
          autoComplete="tel"
          placeholder="077 123 4567"
          maxLength={30}
          onChange={(e) => update({ mobile: e.target.value })}
          aria-describedby="cake-mobile-hint"
        />
        <span id="cake-mobile-hint" className="cake-hint">
          {t('mobileHint')}
        </span>
      </label>
      <label className="cake-field">
        {t('email')}
        <input
          value={draft.email}
          type="email"
          autoComplete="email"
          maxLength={254}
          onChange={(e) => update({ email: e.target.value })}
        />
      </label>
      {/* The spam guard: people never see this field, form-filling scripts fill it in. */}
      <div className="cake-hp" aria-hidden="true">
        <label>
          {t('honeypot')}
          <input
            name="website"
            tabIndex={-1}
            autoComplete="off"
            value={draft.website}
            onChange={(e) => update({ website: e.target.value })}
          />
        </label>
      </div>
    </div>
  );
}

export function ReviewStep({
  page,
  product,
  draft,
  price,
  t,
  language,
}: {
  page: ShopPage;
  product: PortalProduct;
  draft: Draft;
  price: NonNullable<ReturnType<typeof pricing>>;
  t: T;
  language: Language;
}) {
  return (
    <div className="cake-step">
      <h2>{t('stepReview')}</h2>
      <dl className="cake-summary">
        <dt>{t('stepCake')}</dt>
        <dd>{product.name}</dd>
        {price.parts.map((part) => (
          <div key={part.group} className="cake-summary-row">
            <dt>{t(part.group)}</dt>
            <dd>
              {part.colour && (
                <span className="cake-swatch" style={{ background: part.colour }} aria-hidden="true" />
              )}
              {part.label}
              <span className="cake-summary-amount">{rupees(part.amount)}</span>
            </dd>
          </div>
        ))}
        {draft.choice.message?.trim() && (
          <div className="cake-summary-row">
            <dt>{t('message')}</dt>
            <dd>
              “{draft.choice.message.trim()}”
              {price.message > 0 && <span className="cake-summary-amount">{rupees(price.message)}</span>}
            </dd>
          </div>
        )}
        {draft.photos.length > 0 && (
          <div className="cake-summary-row">
            <dt>{t('photos')}</dt>
            <dd>{draft.photos.length}</dd>
          </div>
        )}
        <dt>{t('pickup')}</dt>
        <dd>
          {dayLabel(draft.date, language)} {draft.time}
        </dd>
        <dt>{t('name')}</dt>
        <dd>
          {draft.name.trim()} · {draft.mobile.trim()}
        </dd>
      </dl>
      <dl className="cake-totals">
        <dt>{t('total')}</dt>
        <dd>{rupees(price.total)}</dd>
        <dt>{t('deposit')}</dt>
        <dd>
          <strong>{rupees(price.deposit)}</strong>
        </dd>
        <dt>{t('balance')}</dt>
        <dd>{rupees(price.balance)}</dd>
      </dl>
      <p className="cake-hint">{t('depositNote')}</p>
      {page.payments.bank_transfer && <p className="cake-hint">{t('transferTitle')}</p>}
    </div>
  );
}

/** After sending: the request number and the link to its status page. */
export function SentView({ sent, t }: { sent: Submitted; t: T }) {
  const [copied, setCopied] = useState(false);
  const link = `${window.location.origin}/cake-order#${sent.token}`;
  return (
    <section className="cake-step cake-sent" aria-labelledby="cake-sent-title">
      <h2 id="cake-sent-title">
        <Check size={22} aria-hidden="true" /> {t('sentTitle')}
      </h2>
      <p>{t('sentBody', { number: sent.number })}</p>
      <a className="cake-button" href={`/cake-order#${sent.token}`}>
        {t('openStatus')}
      </a>
      <button
        type="button"
        className="cake-button ghost"
        onClick={() =>
          void navigator.clipboard?.writeText(link).then(
            () => setCopied(true),
            () => setCopied(false),
          )
        }
      >
        {copied ? t('copied') : t('copyLink')}
      </button>
    </section>
  );
}
