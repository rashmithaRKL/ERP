import { useEffect, useRef, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { AlertTriangle, LoaderCircle, RotateCcw } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Panel } from '../../components';
import { request } from '../../lib/api';
import { newRequestKey } from '../../lib/idempotency';
import { ADMIN, useDebounced, useInvalidateAdmin } from '../admin/api';
import { QueryState, Tone } from '../admin/shared';
import type { NotificationEvent, Overview, Preview, TemplateRow } from './api';
import { LANGUAGES, smsInfo } from './api';
import { useLocale } from '../i18n/LocaleProvider';
import type { ShopText } from '../i18n/shop/keys';

const FORMATS: Record<string, ShopText> = { TEXT: 'SMS and WhatsApp', EMAIL: 'E-mail' };

/**
 * Templates per event, format (SMS/WhatsApp text or e-mail) and language. The preview fills the variables with sample
 * values through `POST /admin/notifications/preview`, which also checks them; saving and resetting are ADMIN commands.
 */
export function TemplateEditor({ overview }: { overview: Overview }) {
  const { known, t } = useLocale();
  const templates = useQuery({
    queryKey: [ADMIN, 'notification-templates'],
    queryFn: () => request<{ items: TemplateRow[] }>('/admin/notifications/templates'),
  });
  const [eventKey, setEventKey] = useState(overview.events[0]?.key ?? '');
  const event = overview.events.find((e) => e.key === eventKey) ?? overview.events[0];
  const [format, setFormat] = useState('TEXT');
  const [language, setLanguage] = useState(overview.settings.defaultLanguage);
  const chosenFormat = event?.formats.includes(format) ? format : (event?.formats[0] ?? 'TEXT');
  const row = templates.data?.items.find(
    (t) => t.event === event?.key && t.format === chosenFormat && t.language === language,
  );
  return (
    <Panel
      title={t('Templates')}
      subtitle={t(
        'Write each message in English, Sinhala and Tamil. Variables in {{braces}} are filled in when it is sent.',
      )}
    >
      <div className="notify-template-pick">
        <label className="field">
          <span>{t('Message')}</span>
          <select value={event?.key} onChange={(e) => setEventKey(e.target.value)}>
            {overview.events.map((e) => (
              <option key={e.key} value={e.key}>
                {known(e.label) ?? e.label}
              </option>
            ))}
          </select>
        </label>
        {event && event.formats.length > 1 && (
          <label className="field">
            <span>{t('Format')}</span>
            <select value={chosenFormat} onChange={(e) => setFormat(e.target.value)}>
              {event.formats.map((f) => (
                <option key={f} value={f}>
                  {FORMATS[f] ? t(FORMATS[f]) : f}
                </option>
              ))}
            </select>
          </label>
        )}
        <div className="field">
          <span>{t('Language')}</span>
          <div className="adm-kinds" role="radiogroup" aria-label={t('Template language')}>
            {LANGUAGES.map((l) => (
              <button
                key={l.code}
                type="button"
                role="radio"
                aria-checked={language === l.code}
                className={language === l.code ? 'active' : ''}
                onClick={() => setLanguage(l.code)}
              >
                {t(l.label)}
              </button>
            ))}
          </div>
        </div>
      </div>
      <QueryState pending={templates.isPending} error={templates.error} retry={() => templates.refetch()}>
        {event && row ? (
          <TemplateForm
            key={`${row.event}-${row.format}-${row.language}-${row.custom}-${row.body}`}
            event={event}
            row={row}
          />
        ) : (
          <p className="adm-state">{t('No template for this choice.')}</p>
        )}
      </QueryState>
    </Panel>
  );
}

function TemplateForm({ event, row }: { event: NotificationEvent; row: TemplateRow }) {
  const { t } = useLocale();
  const { notify } = useWorkspace();
  const invalidate = useInvalidateAdmin();
  const email = row.format === 'EMAIL';
  const [subject, setSubject] = useState(row.subject ?? '');
  const [body, setBody] = useState(row.body);
  const [whatsapp, setWhatsapp] = useState(row.whatsappTemplate ?? '');
  const [busy, setBusy] = useState('');
  const [error, setError] = useState('');
  const [key, setKey] = useState(newRequestKey);
  const bodyRef = useRef<HTMLTextAreaElement>(null);
  const draftSubject = useDebounced(subject, 350);
  const draftBody = useDebounced(body, 350);
  const preview = useQuery({
    queryKey: [ADMIN, 'notification-preview', event.key, row.format, row.language, draftSubject, draftBody],
    queryFn: ({ signal }) =>
      request<Preview>(
        '/admin/notifications/preview',
        { event: event.key, format: row.format, subject: email ? draftSubject : null, body: draftBody },
        undefined,
        { signal, idempotencyKey: false },
      ),
    enabled: draftBody.trim().length > 0,
  });
  const changed =
    subject !== (row.subject ?? '') || body !== row.body || whatsapp !== (row.whatsappTemplate ?? '');
  useEffect(() => setError(''), [subject, body, whatsapp]);

  const insert = (variable: string) => {
    const area = bodyRef.current;
    const token = `{{${variable}}}`;
    if (!area) return setBody((b) => b + token);
    const start = area.selectionStart ?? body.length;
    const end = area.selectionEnd ?? body.length;
    setBody(body.slice(0, start) + token + body.slice(end));
    requestAnimationFrame(() => {
      area.focus();
      area.setSelectionRange(start + token.length, start + token.length);
    });
  };

  async function run(kind: 'save' | 'reset') {
    setBusy(kind);
    setError('');
    const path = `/admin/notifications/templates/${event.key}/${row.format}/${row.language}`;
    try {
      if (kind === 'save')
        await request(
          path,
          { subject: email ? subject : null, body, whatsappTemplate: email ? null : whatsapp.trim() || null },
          key,
        );
      else await request(`${path}/reset`, {}, newRequestKey());
      setKey(newRequestKey());
      notify(kind === 'save' ? t('Template saved.') : t('Template back to the built-in wording.'));
      await invalidate();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy('');
    }
  }

  return (
    <div className="notify-template">
      <div className="notify-template-edit">
        <div className="notify-template-state">
          {row.custom ? (
            <Tone tone="blue">{t('Edited for this workspace')}</Tone>
          ) : (
            <Tone tone="gray">{t('Built-in wording')}</Tone>
          )}
        </div>
        {email && (
          <label className="field">
            <span>{t('Subject')}</span>
            <input value={subject} maxLength={200} onChange={(e) => setSubject(e.target.value)} />
          </label>
        )}
        <label className="field">
          <span>{t('Message')}</span>
          <textarea
            ref={bodyRef}
            rows={email ? 10 : 5}
            maxLength={email ? 5000 : 1000}
            value={body}
            onChange={(e) => setBody(e.target.value)}
          />
        </label>
        <div>
          <span className="adm-label">{t('Insert a variable')}</span>
          <div className="notify-variables">
            {['shop', ...event.variables].map((v) => (
              <button key={v} type="button" className="notify-variable" onClick={() => insert(v)}>
                {`{{${v}}}`}
              </button>
            ))}
          </div>
        </div>
        {!email && event.channels.includes('WHATSAPP') && (
          <label className="field">
            <span>
              {t('Approved WhatsApp template name')} <small>{t('Optional')}</small>
            </span>
            <input
              value={whatsapp}
              maxLength={120}
              placeholder="cake_ready"
              pattern="[a-z0-9_]{1,120}"
              onChange={(e) => setWhatsapp(e.target.value)}
            />
            <em>
              {t(
                'WhatsApp only delivers business-started messages from templates Meta approved. The variables go in the order they appear above.',
              )}
            </em>
          </label>
        )}
        {error && (
          <div className="form-error" role="alert">
            {error}
          </div>
        )}
        <div className="adm-policy-foot">
          <button
            type="button"
            className="button secondary small"
            disabled={!!busy || !row.custom}
            onClick={() => void run('reset')}
          >
            {busy === 'reset' ? <LoaderCircle className="spin" size={13} /> : <RotateCcw size={13} />}
            {t('Use built-in wording')}
          </button>
          <button
            type="button"
            className="button primary small"
            disabled={!!busy || !changed || !body.trim()}
            onClick={() => void run('save')}
          >
            {busy === 'save' && <LoaderCircle className="spin" size={13} />}
            {t('Save template')}
          </button>
        </div>
      </div>
      <TemplatePreview email={email} preview={preview.data} loading={preview.isFetching} />
    </div>
  );
}

/** The message as a customer would see it: a text bubble with its SMS size, or an e-mail with its subject. */
export function TemplatePreview({
  email,
  preview,
  loading = false,
}: {
  email: boolean;
  preview: Preview | undefined;
  loading?: boolean;
}) {
  const { t } = useLocale();
  return (
    <section className="notify-preview" aria-label={t('Preview')} aria-busy={loading}>
      <span className="adm-label">{t('Preview with sample values')}</span>
      {preview?.problem && (
        <div className="adm-note warning" role="alert">
          <AlertTriangle size={14} />
          <span>{preview.problem}</span>
        </div>
      )}
      {preview && email && (
        <div className="notify-mail">
          <strong>{preview.subject}</strong>
          <p>{preview.body}</p>
        </div>
      )}
      {preview && !email && (
        <>
          <p className="notify-bubble">{preview.body}</p>
          <span className="adm-muted">{smsInfo(preview.sms, t)}</span>
        </>
      )}
      {!preview && (
        <span className="adm-muted">
          {loading ? t('Preparing preview…') : t('Write a message to see it here.')}
        </span>
      )}
    </section>
  );
}
