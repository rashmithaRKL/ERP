import type { ReactNode } from 'react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { renderToStaticMarkup } from 'react-dom/server';
import { beforeAll, describe, expect, it } from 'vitest';
import { WorkspaceProvider } from '../../app/workspace';
import type { Workspace } from '../../app/workspace';
import { MotionProvider } from '../../motion/motion';
import { SendReceipt, SendReceiptForm, sentLabel } from '../pos/SendReceipt';
import type { Overview } from './api';
import {
  filtered,
  logQuery,
  mobileProblem,
  NO_FILTERS,
  normalisePhone,
  reasonLabel,
  settingsBody,
  settingsProblem,
  smsInfo,
  sourceLabel,
  statusTone,
} from './api';
import { DeliveryLog, InboxMessage, LogFilterBar, OptOuts, TestInbox } from './DeliveryLog';
import { NotificationsTab } from './NotificationsTab';
import { TemplatePreview } from './TemplateEditor';
import { SHOP_LOCALES, expectTranslated, loadShopLanguages } from '../i18n/shopTesting';

const noop = () => undefined;

function render(node: ReactNode, cache: [readonly unknown[], unknown][] = []) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  for (const [key, value] of cache) client.setQueryData(key, value);
  return renderToStaticMarkup(
    <QueryClientProvider client={client}>
      <MotionProvider>
        <WorkspaceProvider value={{ notify: noop, can: () => true } as unknown as Workspace}>
          {node}
        </WorkspaceProvider>
      </MotionProvider>
    </QueryClientProvider>,
  );
}

const overview: Overview = {
  channels: [
    { channel: 'SMS', provider: 'dev', ready: true, development: true, detail: 'Development inbox' },
    { channel: 'WHATSAPP', provider: 'none', ready: false, development: false, detail: '' },
    {
      channel: 'EMAIL',
      provider: 'smtp',
      ready: true,
      development: false,
      detail: 'SMTP mail.example.lk:587 (starttls)',
    },
  ],
  devInbox: true,
  settings: {
    shop: 'Choice Of Collection',
    senderName: 'Choice Of Collection',
    smsSenderId: null,
    defaultSmsSenderId: null,
    replyTo: null,
    defaultLanguage: 'si',
    ownerPhone: '+94771230000',
    ownerEmail: 'owner@choiceofcollection.demo',
    summaryTime: '21:00',
    reminderTime: '10:00',
    smsHourlyLimit: 200,
    whatsappHourlyLimit: 200,
    emailHourlyLimit: 500,
    version: 3,
  },
  events: [
    {
      key: 'CAKE_ORDER_READY',
      label: 'Cake ready',
      description: 'When a cake is marked ready for pickup.',
      audience: 'CUSTOMER',
      toggleable: true,
      channels: ['SMS', 'WHATSAPP'],
      formats: ['TEXT'],
      enabled: ['SMS', 'WHATSAPP'],
      variables: ['customer', 'order', 'balance'],
    },
    {
      key: 'PASSWORD_RESET',
      label: 'Password reset',
      description: 'Account e-mail.',
      audience: 'ACCOUNT',
      toggleable: false,
      channels: ['EMAIL'],
      formats: ['EMAIL'],
      enabled: ['EMAIL'],
      variables: ['link'],
    },
  ],
  languages: [],
  last24h: { sent: 12, failed: 1, waiting: 0, skipped: 2 },
};

describe('notification settings', () => {
  const form = {
    senderName: ' Choice Of Collection ',
    smsSenderId: 'ChoiceOfCol',
    replyTo: '',
    defaultLanguage: 'si',
    ownerPhone: '077 123 0000',
    ownerEmail: 'owner@choiceofcollection.lk',
    summaryTime: '21:00',
    reminderTime: '10:00',
    smsHourlyLimit: '200',
    whatsappHourlyLimit: '200',
    emailHourlyLimit: '500',
  };

  it('accepts a complete form and sends blanks as null with the version', () => {
    expect(settingsProblem(form)).toBe('');
    expect(settingsBody(form, 3)).toEqual({
      senderName: 'Choice Of Collection',
      smsSenderId: 'ChoiceOfCol',
      replyTo: null,
      defaultLanguage: 'si',
      ownerPhone: '077 123 0000',
      ownerEmail: 'owner@choiceofcollection.lk',
      summaryTime: '21:00',
      reminderTime: '10:00',
      smsHourlyLimit: 200,
      whatsappHourlyLimit: 200,
      emailHourlyLimit: 500,
      version: 3,
    });
  });

  it('explains the first problem in words', () => {
    expect(settingsProblem({ ...form, smsSenderId: 'CakeRBakersLK' })).toContain('at most 11');
    expect(settingsProblem({ ...form, ownerPhone: '011 234 5678' })).toContain('mobile number (07X)');
    expect(settingsProblem({ ...form, ownerEmail: 'owner' })).toContain('e-mail address');
    expect(settingsProblem({ ...form, summaryTime: '' })).toContain('end-of-day summary');
    expect(settingsProblem({ ...form, emailHourlyLimit: '0' })).toContain('e-mail hourly limit');
  });

  it('shows channel status, the shop details and only the events an administrator can switch', () => {
    const html = render(<NotificationsTab />, [[['admin', 'notifications'], overview]]);
    expect(html).toContain('Development inbox');
    expect(html).toContain('<span class="tab-label">Test inbox</span>');
    expect(html).toContain('SMTP mail.example.lk:587 (starttls)');
    expect(html).toContain('Not set up');
    expect(html).toContain('<strong>12</strong> sent (24 h)');
    expect(html).toContain('<strong>1</strong> failed');
    expect(html).toContain('value="+94771230000"');
    expect(html).toContain('Channels for Cake ready');
    expect(html).toContain('WhatsApp (off)');
    expect(html).not.toContain('Channels for Password reset');
    expect(html).toContain('Send summary now');
  });

  it('leaves the test inbox out where the server has none', () => {
    const html = render(<NotificationsTab />, [
      [['admin', 'notifications'], { ...overview, devInbox: false }],
    ]);
    expect(html).not.toContain('<span class="tab-label">Test inbox</span>');
  });
});

describe('template preview', () => {
  it('shows a text message with its SMS size', () => {
    const html = renderToStaticMarkup(
      <TemplatePreview
        email={false}
        preview={{
          subject: null,
          body: 'Choice Of Collection: CK-000123 සූදානම්',
          sms: { characters: 30, unicode: true, segments: 1 },
          variables: ['shop', 'order'],
          problem: null,
        }}
      />,
    );
    expect(html).toContain('notify-bubble');
    expect(html).toContain('Choice Of Collection: CK-000123 සූදානම්');
    expect(html).toContain('1 SMS (Sinhala/Tamil letters) · 30 characters');
    expect(html).not.toContain('role="alert"');
  });

  it('shows an e-mail with its subject and the server’s problem', () => {
    const html = renderToStaticMarkup(
      <TemplatePreview
        email
        preview={{
          subject: 'Choice Of Collection end of day',
          body: 'Sales Rs. 25,000.00',
          sms: null,
          variables: [],
          problem: 'Unknown variable {{name}}. Use {{shop}}, {{date}}',
        }}
      />,
    );
    expect(html).toContain('<strong>Choice Of Collection end of day</strong>');
    expect(html).toContain('role="alert"');
    expect(html).toContain('Unknown variable {{name}}');
  });

  it('counts SMS parts', () => {
    expect(smsInfo({ characters: 200, unicode: false, segments: 2 })).toBe('2 SMS · 200 characters');
    expect(smsInfo(null)).toBe('');
  });
});

describe('delivery log', () => {
  it('sends only the filters that are set', () => {
    expect(logQuery(NO_FILTERS)).toEqual({ limit: 50 });
    expect(filtered(NO_FILTERS)).toBe(false);
    const filters = { ...NO_FILTERS, status: 'FAILED', channel: 'SMS', q: ' CK-1 ', from: '2026-12-01' };
    expect(logQuery(filters, 25)).toEqual({
      limit: 25,
      status: 'FAILED',
      channel: 'SMS',
      q: 'CK-1',
      from: '2026-12-01',
    });
    expect(filtered(filters)).toBe(true);
  });

  it('puts statuses, reasons and sources in words', () => {
    expect(statusTone('SKIPPED')).toEqual({ label: 'Not sent', tone: 'gray' });
    expect(statusTone('SENT').tone).toBe('green');
    expect(reasonLabel('OPTED_OUT')).toContain('asked not to receive');
    expect(reasonLabel('HTTP_503')).toBe('The provider answered with error 503');
    expect(reasonLabel('SOMETHING_NEW')).toBe('Something new');
    expect(sourceLabel('POS_PICKUP', 'CK-000123')).toBe('Order CK-000123');
    expect(sourceLabel('DAILY_SUMMARY', null)).toBe('Summary');
    expect(sourceLabel(null, null)).toBe('—');
  });

  it('offers every status, channel and event, and clears filters once one is set', () => {
    const plain = renderToStaticMarkup(
      <LogFilterBar filters={NO_FILTERS} events={overview.events} onChange={noop} />,
    );
    expect(plain).toContain('<option value="SKIPPED">Not sent</option>');
    expect(plain).toContain('<option value="WHATSAPP">WhatsApp</option>');
    expect(plain).toContain('<option value="PASSWORD_RESET">Password reset</option>');
    expect(plain).not.toContain('Clear filters');
    const set = renderToStaticMarkup(
      <LogFilterBar
        filters={{ ...NO_FILTERS, event: 'CAKE_ORDER_READY' }}
        events={overview.events}
        onChange={noop}
      />,
    );
    expect(set).toContain('Clear filters');
  });

  it('shows a test inbox message in full', () => {
    const html = renderToStaticMarkup(
      <InboxMessage
        message={{
          id: 'i1',
          channel: 'SMS',
          event_label: 'Cake ready',
          recipient: '+94771234567',
          sender: 'Choice Of Collection',
          subject: null,
          body: 'Choice Of Collection: Hi Nethmi, your cake CK-000123 is ready.',
          whatsapp_template: null,
          created_at: '2026-12-24T10:00:00Z',
        }}
      />,
    );
    expect(html).toContain('+94771234567');
    expect(html).toContain('from Choice Of Collection');
    expect(html).toContain('your cake CK-000123 is ready.');
  });
});

describe('send receipt', () => {
  it('normalises Sri Lankan numbers like the server', () => {
    expect(normalisePhone('077 123 4567')).toBe('+94771234567');
    expect(normalisePhone('+94 77 123 4567')).toBe('+94771234567');
    expect(normalisePhone('0094771234567')).toBe('+94771234567');
    expect(normalisePhone('771234567')).toBe('+94771234567');
    expect(normalisePhone('+9477123456')).toBeNull();
    expect(normalisePhone('12345')).toBeNull();
    expect(mobileProblem('011 234 5678')).toContain('mobile number (07X)');
    expect(mobileProblem('')).toContain('Enter');
    expect(mobileProblem('+44 7700 900123')).toBe('');
  });

  it('is hidden until an administrator switches digital receipts on, and offline', () => {
    expect(render(<SendReceipt saleId="s1" />, [[['pos', 'receipt-messages', 's1'], { channels: [] }]])).toBe(
      '',
    );
    expect(
      render(<SendReceipt saleId="s1" online={false} />, [
        [['pos', 'receipt-messages', 's1'], { channels: ['SMS'] }],
      ]),
    ).toBe('');
    const html = render(<SendReceipt saleId="s1" />, [
      [['pos', 'receipt-messages', 's1'], { channels: ['SMS'] }],
    ]);
    expect(html).toContain('aria-label="Customer mobile number"');
    expect(html).toContain('Send by SMS');
  });

  it('lets the cashier choose between SMS and WhatsApp when both are on', () => {
    const html = renderToStaticMarkup(<SendReceiptForm channels={['SMS', 'WHATSAPP']} onSend={noop} />);
    expect(html).toContain('role="radiogroup"');
    expect(html).toContain('aria-checked="true"');
    expect(html).toContain('>WhatsApp<');
    const failed = renderToStaticMarkup(
      <SendReceiptForm
        channels={['SMS']}
        onSend={noop}
        error="Enter a mobile number (07X) for SMS and WhatsApp"
      />,
    );
    expect(failed).toContain('role="alert"');
  });

  it('reports what happened to the message', () => {
    expect(sentLabel({ status: 'QUEUED', recipient: '+9477•••567', channel: 'SMS' })).toBe(
      'Sending by SMS to +9477•••567.',
    );
    expect(
      sentLabel({ status: 'SENT', recipient: '+9477•••567', channel: 'WHATSAPP', duplicate: true }),
    ).toBe('Sent by WhatsApp to +9477•••567.');
    expect(
      sentLabel({ status: 'SKIPPED', statusReason: 'OPTED_OUT', recipient: '+9477•••567', channel: 'SMS' }),
    ).toBe('Not sent: the customer asked not to receive messages.');
  });
});

describe('notification settings in Sinhala and Tamil', () => {
  beforeAll(loadShopLanguages);

  const message = {
    id: 'i1',
    channel: 'SMS',
    event_label: 'Cake ready for pickup',
    recipient: '+94771234567',
    sender: 'Choice Of Collection',
    subject: null,
    body: 'Choice Of Collection: CK-000123',
    whatsapp_template: 'cake_ready',
    created_at: '2026-12-24T10:00:00Z',
  };

  it.each(SHOP_LOCALES)(
    '%s: setup, the log filters, the test inbox and send receipt have no English left',
    async (locale) => {
      await expectTranslated(
        locale,
        <NotificationsTab />,
        (node) => render(node, [[['admin', 'notifications'], overview]]),
        overview,
      );
      await expectTranslated(
        locale,
        <LogFilterBar filters={{ ...NO_FILTERS, status: 'SENT' }} events={overview.events} onChange={noop} />,
        renderToStaticMarkup,
        overview,
      );
      await expectTranslated(locale, <InboxMessage message={message} />, renderToStaticMarkup, message);
      await expectTranslated(
        locale,
        <TemplatePreview
          email={false}
          preview={{
            subject: null,
            body: 'CK-000123',
            sms: { characters: 9, unicode: false, segments: 1 },
            variables: [],
            problem: null,
          }}
        />,
        renderToStaticMarkup,
      );
      await expectTranslated(
        locale,
        <SendReceiptForm channels={['SMS', 'WHATSAPP']} onSend={noop} />,
        renderToStaticMarkup,
      );
    },
  );

  it.each(SHOP_LOCALES)(
    '%s: the delivery log, the test inbox and opt-outs have no English left',
    async (locale) => {
      const page = (items: unknown[]) => ({ pages: [{ items, next: '' }], pageParams: [''] });
      const log = [
        {
          id: 'm1',
          created_at: '2026-12-24T10:00:00Z',
          sent_at: '2026-12-24T10:00:05Z',
          event_label: 'Cake ready for pickup',
          source_type: 'POS_PICKUP',
          source_ref: 'CK-000123',
          channel: 'SMS',
          recipient_masked: '+9477•••567',
          status: 'SKIPPED',
          status_reason: 'OPTED_OUT',
          attempts: 1,
          max_attempts: 5,
          last_error: null,
        },
        {
          id: 'm2',
          created_at: '2026-12-24T09:00:00Z',
          sent_at: null,
          event_label: 'Daily summary',
          source_type: 'DAILY_SUMMARY',
          source_ref: null,
          channel: 'EMAIL',
          recipient_masked: 'o•••@choiceofcollection.demo',
          status: 'FAILED',
          status_reason: 'HTTP_503',
          attempts: 5,
          max_attempts: 5,
          last_error: null,
        },
      ];
      const optOuts = [
        {
          id: 'o1',
          address_masked: '+9477•••111',
          partner_name: 'Nadeesha Silva',
          reason: null,
          created_at: '2026-12-20T10:00:00Z',
          created_by_name: 'Owner',
        },
      ];
      const lists = (node: ReactNode) =>
        render(node, [
          [['admin', 'notification-messages', logQuery({ ...NO_FILTERS, q: '' })], page(log)],
          [['admin', 'notification-inbox', { channel: '', limit: 20 }], page([message])],
          [['admin', 'notification-opt-outs', { limit: 50 }], page(optOuts)],
        ]);
      const data = [log, overview, message, optOuts];
      expect(await expectTranslated(locale, <DeliveryLog events={overview.events} />, lists, data)).toContain(
        'CK-000123',
      );
      expect(await expectTranslated(locale, <TestInbox />, lists, data)).toContain('+94771234567');
      expect(await expectTranslated(locale, <OptOuts />, lists, data)).toContain('+9477•••111');
    },
  );
});
