import { useState } from 'react';
import type { FormEvent } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Info, LoaderCircle, Mail, MessageCircle, MessageSquare, Send } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Panel } from '../../components';
import { request } from '../../lib/api';
import { fmt } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import { Tabs } from '../../motion/motion';
import { ADMIN, useInvalidateAdmin } from '../admin/api';
import { QueryState, Tone } from '../admin/shared';
import type { ChannelStatus, NotificationEvent, NotificationSettings, Overview } from './api';
import { channelLabel, LANGUAGES, settingsBody, settingsProblem } from './api';
import { DeliveryLog, OptOuts, TestInbox } from './DeliveryLog';
import { TemplateEditor } from './TemplateEditor';
import './notifications.css';
import { useLocale } from '../i18n/LocaleProvider';
import type { ShopText } from '../i18n/shop/keys';

export const NOTIFICATIONS = [ADMIN, 'notifications'] as const;

const PROVIDERS: Record<string, ShopText> = {
  dev: 'Development inbox',
  smtp: 'SMTP mail server',
  http: 'SMS gateway (HTTP)',
  cloud: 'WhatsApp Cloud API',
  none: 'Not set up',
};

const ICONS: Record<string, typeof Mail> = { SMS: MessageSquare, WHATSAPP: MessageCircle, EMAIL: Mail };

/**
 * V124 Administration → Notifications (ADMIN): channel status, shop details and schedule, which events send on which
 * channel, templates in English, Sinhala and Tamil, the delivery log, opt-outs and, in the demo and development, the
 * test inbox that stands in for a real SMS, WhatsApp or e-mail provider.
 */
export function NotificationsTab() {
  const { t } = useLocale();
  const overview = useQuery({
    queryKey: NOTIFICATIONS,
    queryFn: () => request<Overview>('/admin/notifications'),
  });
  const [section, setSection] = useState('setup');
  const data = overview.data;
  const sections = [
    { value: 'setup', label: t('Setup') },
    { value: 'templates', label: t('Templates') },
    { value: 'log', label: t('Delivery log') },
    ...(data?.devInbox ? [{ value: 'inbox', label: t('Test inbox') }] : []),
    { value: 'opt-outs', label: t('Opt-outs') },
  ];
  return (
    <div className="admin-section notify">
      <QueryState pending={overview.isPending} error={overview.error} retry={() => overview.refetch()}>
        {data && (
          <>
            <div className="notify-head">
              <Tabs
                compact
                label={t('Notification sections')}
                items={sections}
                value={section}
                onChange={setSection}
              />
              <div className="adm-actions" aria-label={t('Last 24 hours')}>
                <span className="adm-chip">
                  <strong>{fmt(data.last24h.sent)}</strong> {t('sent (24 h)')}
                </span>
                {Number(data.last24h.waiting) > 0 && (
                  <span className="adm-chip">
                    <strong>{fmt(data.last24h.waiting)}</strong> {t('waiting')}
                  </span>
                )}
                {Number(data.last24h.failed) > 0 && (
                  <span className="adm-chip">
                    <strong>{fmt(data.last24h.failed)}</strong> {t('failed')}
                  </span>
                )}
              </div>
            </div>
            {section === 'setup' && <Setup overview={data} />}
            {section === 'templates' && <TemplateEditor overview={data} />}
            {section === 'log' && <DeliveryLog events={data.events} />}
            {section === 'inbox' && data.devInbox && <TestInbox />}
            {section === 'opt-outs' && <OptOuts />}
          </>
        )}
      </QueryState>
    </div>
  );
}

function Setup({ overview }: { overview: Overview }) {
  const { t } = useLocale();
  return (
    <>
      <Panel
        title={t('Channels')}
        subtitle={t(
          "Providers are set up in the server's configuration, so passwords and keys never reach the database or this page.",
        )}
      >
        <ChannelStatusList channels={overview.channels} />
      </Panel>
      <SettingsForm key={overview.settings.version} settings={overview.settings} />
      <Panel
        title={t('Messages to send')}
        subtitle={t('Choose the channels for each event. Customers who opted out are never messaged.')}
      >
        <EventToggles events={overview.events} channels={overview.channels} />
      </Panel>
      <TrySending overview={overview} />
    </>
  );
}

/** One card per channel: provider, whether it can send, and the non-secret detail (host, gateway). */
export function ChannelStatusList({ channels }: { channels: ChannelStatus[] }) {
  const { t } = useLocale();
  return (
    <ul className="notify-channels">
      {channels.map((c) => {
        const Icon = ICONS[c.channel] ?? MessageSquare;
        const provider = PROVIDERS[c.provider] ?? c.provider;
        const shown = PROVIDERS[c.provider] ? t(PROVIDERS[c.provider]) : c.provider;
        return (
          <li key={c.channel}>
            <Icon size={18} aria-hidden />
            <div>
              <strong>{channelLabel(c.channel, t)}</strong>
              <span>{shown}</span>
              {c.detail && c.detail !== provider && <small>{c.detail}</small>}
            </div>
            {c.ready ? (
              <Tone tone={c.development ? 'blue' : 'green'}>
                {c.development ? t('Test inbox') : t('Ready')}
              </Tone>
            ) : (
              <Tone tone="gray">{t('Off')}</Tone>
            )}
          </li>
        );
      })}
    </ul>
  );
}

function SettingsForm({ settings }: { settings: NotificationSettings }) {
  const { t } = useLocale();
  const { notify } = useWorkspace();
  const invalidate = useInvalidateAdmin();
  const [form, setForm] = useState<Record<string, string>>(() => ({
    senderName: settings.senderName ?? '',
    smsSenderId: settings.smsSenderId ?? '',
    replyTo: settings.replyTo ?? '',
    defaultLanguage: settings.defaultLanguage,
    ownerPhone: settings.ownerPhone ?? '',
    ownerEmail: settings.ownerEmail ?? '',
    summaryTime: settings.summaryTime,
    reminderTime: settings.reminderTime,
    smsHourlyLimit: String(settings.smsHourlyLimit),
    whatsappHourlyLimit: String(settings.whatsappHourlyLimit),
    emailHourlyLimit: String(settings.emailHourlyLimit),
  }));
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [key, setKey] = useState(newRequestKey);
  const set = (name: string) => (e: { target: { value: string } }) =>
    setForm((f) => ({ ...f, [name]: e.target.value }));

  async function save(e: FormEvent) {
    e.preventDefault();
    const problem = settingsProblem(form);
    if (problem) return setError(problem);
    setBusy(true);
    setError('');
    try {
      await request('/admin/notifications/settings', settingsBody(form, settings.version), key);
      setKey(newRequestKey());
      notify(t('Notification settings saved.'));
      await invalidate();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <Panel
      title={t('Shop details and schedule')}
      subtitle={t('How messages are signed, and when the daily messages go out.')}
    >
      <form className="notify-form" onSubmit={save}>
        <div className="adm-form-grid">
          <label className="field">
            <span>{t('Shop name in messages')}</span>
            <input
              value={form.senderName}
              maxLength={80}
              placeholder={settings.shop}
              onChange={set('senderName')}
            />
          </label>
          <label className="field">
            <span>
              {t('SMS sender ID')} <small>{t('Optional')}</small>
            </span>
            <input
              value={form.smsSenderId}
              maxLength={11}
              placeholder={settings.defaultSmsSenderId ?? t('Registered with the SMS provider')}
              onChange={set('smsSenderId')}
            />
          </label>
          <label className="field">
            <span>{t('Owner’s mobile (daily summary)')}</span>
            <input
              type="tel"
              inputMode="tel"
              value={form.ownerPhone}
              placeholder="077 123 4567"
              onChange={set('ownerPhone')}
            />
          </label>
          <label className="field">
            <span>{t('Owner’s e-mail (daily summary)')}</span>
            <input type="email" value={form.ownerEmail} onChange={set('ownerEmail')} />
          </label>
          <label className="field">
            <span>
              {t('Reply-to e-mail')} <small>{t('Optional')}</small>
            </span>
            <input type="email" value={form.replyTo} onChange={set('replyTo')} />
          </label>
          <label className="field">
            <span>{t('Default language')}</span>
            <select value={form.defaultLanguage} onChange={set('defaultLanguage')}>
              {LANGUAGES.map((l) => (
                <option key={l.code} value={l.code}>
                  {t(l.label)}
                </option>
              ))}
            </select>
          </label>
          <label className="field">
            <span>{t('End-of-day summary at')}</span>
            <input type="time" value={form.summaryTime} onChange={set('summaryTime')} />
          </label>
          <label className="field">
            <span>{t('Pickup reminders (day before) at')}</span>
            <input type="time" value={form.reminderTime} onChange={set('reminderTime')} />
          </label>
        </div>
        <fieldset className="notify-limits">
          <legend>{t('Most messages per hour')}</legend>
          {(
            [
              ['smsHourlyLimit', 'SMS'],
              ['whatsappHourlyLimit', 'WhatsApp'],
              ['emailHourlyLimit', 'E-mail'],
            ] as const
          ).map(([name, label]) => (
            <label key={name} className="field">
              <span>{label}</span>
              <input
                type="number"
                min="1"
                max="10000"
                step="1"
                inputMode="numeric"
                value={form[name]}
                onChange={set(name)}
              />
            </label>
          ))}
        </fieldset>
        {error && (
          <div className="form-error" role="alert">
            {error}
          </div>
        )}
        <div className="adm-policy-foot">
          <span className="adm-muted">
            {t('Times are Sri Lanka time. Messages over the hourly limit wait for the next hour.')}
          </span>
          <button className="button primary small" disabled={busy}>
            {busy && <LoaderCircle className="spin" size={13} />}
            {t('Save settings')}
          </button>
        </div>
      </form>
    </Panel>
  );
}

/** Per event, the channels it sends on; a click saves at once. */
export function EventToggles({
  events,
  channels,
  onChange,
}: {
  events: NotificationEvent[];
  channels: ChannelStatus[];
  onChange?: (event: NotificationEvent, channels: string[]) => Promise<void>;
}) {
  const { known, t } = useLocale();
  const ready = new Set(channels.filter((c) => c.ready).map((c) => c.channel));
  const save = useEventSave();
  const [busy, setBusy] = useState('');
  const [error, setError] = useState('');
  const toggle = async (event: NotificationEvent, channel: string) => {
    const next = event.enabled.includes(channel)
      ? event.enabled.filter((c) => c !== channel)
      : [...event.enabled, channel];
    setBusy(event.key);
    setError('');
    try {
      await (onChange ?? save)(event, next);
    } catch (err) {
      setError(`${known(event.label) ?? event.label}: ${(err as Error).message}`);
    } finally {
      setBusy('');
    }
  };
  return (
    <div className="notify-events">
      {error && (
        <div className="form-error" role="alert">
          {error}
        </div>
      )}
      <ul>
        {events
          .filter((e) => e.toggleable)
          .map((event) => (
            <li key={event.key}>
              <div>
                <strong>{known(event.label) ?? event.label}</strong>
                <span>{known(event.description) ?? event.description}</span>
              </div>
              <div
                className="adm-roles"
                role="group"
                aria-label={t('Channels for {event}', { event: known(event.label) ?? event.label })}
              >
                {event.channels.map((channel) => {
                  const on = event.enabled.includes(channel);
                  return (
                    <label
                      key={channel}
                      className={`adm-role ${on ? 'on' : ''}`}
                      title={
                        ready.has(channel)
                          ? undefined
                          : t('{channel} is not set up: nothing is sent yet', {
                              channel: channelLabel(channel, t),
                            })
                      }
                    >
                      <input
                        type="checkbox"
                        checked={on}
                        disabled={busy === event.key}
                        onChange={() => void toggle(event, channel)}
                      />
                      {channelLabel(channel, t)}
                      {on && !ready.has(channel) ? ` (${t('off')})` : ''}
                    </label>
                  );
                })}
              </div>
            </li>
          ))}
      </ul>
    </div>
  );
}

function useEventSave() {
  const invalidate = useInvalidateAdmin();
  return async (event: NotificationEvent, channels: string[]) => {
    await request(`/admin/notifications/events/${event.key}`, { channels }, newRequestKey());
    await invalidate();
  };
}

function TrySending({ overview }: { overview: Overview }) {
  const { t } = useLocale();
  const { notify } = useWorkspace();
  const invalidate = useInvalidateAdmin();
  const [channel, setChannel] = useState('SMS');
  const [address, setAddress] = useState('');
  const [language, setLanguage] = useState(overview.settings.defaultLanguage);
  const [busy, setBusy] = useState('');
  const [error, setError] = useState('');
  const [testKey, setTestKey] = useState(newRequestKey);
  const summaryOn = (overview.events.find((e) => e.key === 'OWNER_DAILY_SUMMARY')?.enabled.length ?? 0) > 0;

  async function run(kind: 'test' | 'summary', e?: FormEvent) {
    e?.preventDefault();
    setBusy(kind);
    setError('');
    try {
      if (kind === 'test') {
        const result = await request<{ status: string; recipient: string }>(
          '/admin/notifications/test',
          { channel, address: address.trim(), language },
          testKey,
        );
        setTestKey(newRequestKey());
        notify(
          result.status === 'SKIPPED'
            ? t('The test message was not sent. See the delivery log for the reason.')
            : t('Test {channel} queued for {recipient}.', {
                channel: channelLabel(channel, t),
                recipient: result.recipient,
              }),
        );
      } else {
        const result = await request<{ messages: unknown[] }>(
          '/admin/notifications/summary',
          {},
          newRequestKey(),
        );
        notify(
          result.messages.length === 1
            ? t('End-of-day summary queued (1 message).')
            : t('End-of-day summary queued ({count} messages).', { count: result.messages.length }),
        );
      }
      await invalidate();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy('');
    }
  }

  const email = channel === 'EMAIL';
  return (
    <Panel title={t('Try it')} subtitle={t("Send a test message, or today's end-of-day summary now.")}>
      <form className="notify-form" onSubmit={(e) => void run('test', e)}>
        <div className="notify-try">
          <label className="field">
            <span>{t('Channel')}</span>
            <select value={channel} onChange={(e) => setChannel(e.target.value)}>
              {overview.channels.map((c) => (
                <option key={c.channel} value={c.channel}>
                  {channelLabel(c.channel, t)}
                </option>
              ))}
            </select>
          </label>
          <label className="field">
            <span>{email ? t('E-mail address') : t('Mobile number')}</span>
            <input
              type={email ? 'email' : 'tel'}
              inputMode={email ? 'email' : 'tel'}
              value={address}
              required
              placeholder={email ? 'name@example.lk' : '077 123 4567'}
              onChange={(e) => setAddress(e.target.value)}
            />
          </label>
          <label className="field">
            <span>{t('Language')}</span>
            <select value={language} onChange={(e) => setLanguage(e.target.value)}>
              {LANGUAGES.map((l) => (
                <option key={l.code} value={l.code}>
                  {t(l.label)}
                </option>
              ))}
            </select>
          </label>
          <button className="button secondary small" disabled={!!busy || !address.trim()}>
            {busy === 'test' ? <LoaderCircle className="spin" size={13} /> : <Send size={13} />}
            {t('Send test')}
          </button>
        </div>
        {error && (
          <div className="form-error" role="alert">
            {error}
          </div>
        )}
        <div className="adm-policy-foot">
          <span className="adm-note">
            <Info size={14} />
            <span>
              {summaryOn
                ? t('The summary goes to the owner’s mobile and e-mail above, with today’s sales so far.')
                : t('Switch on “End-of-day summary” above to send it.')}
            </span>
          </span>
          <button
            type="button"
            className="button secondary small"
            disabled={!!busy || !summaryOn}
            onClick={() => void run('summary')}
          >
            {busy === 'summary' && <LoaderCircle className="spin" size={13} />}
            {t('Send summary now')}
          </button>
        </div>
      </form>
    </Panel>
  );
}
