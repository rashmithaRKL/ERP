import type { Workspace } from '../../app/workspace';
import type { Row } from '../../lib/api';
import { request } from '../../lib/api';
import { text } from '../../lib/format';
import { LANGUAGES } from './api';

export type CustomerMessaging = {
  phone: string | null;
  email: string | null;
  phoneOptOut: boolean;
  emailOptOut: boolean;
  language: string | null;
};

const SEND = [
  { value: 'false', label: 'Send messages' },
  { value: 'true', label: 'Do not send messages' },
];

/**
 * V124: a customer's message settings (SALES, ADMIN): stop SMS/WhatsApp to their mobile or e-mail to their address,
 * and the language of their messages. The addresses themselves are edited with the customer.
 */
export async function editCustomerMessaging(workspace: Workspace, partner: Row, onDone?: () => unknown) {
  const path = `/partners/${encodeURIComponent(partner.id)}/messaging`;
  let current: CustomerMessaging;
  try {
    current = await request<CustomerMessaging>(path);
  } catch (err) {
    workspace.notify((err as Error).message);
    return;
  }
  workspace.openForm({
    title: `Messages · ${text(partner.name)}`,
    description:
      'Order updates and digital receipts go to the customer’s mobile by SMS or WhatsApp. A customer who asks to stop receives nothing more.',
    submit: 'Save',
    fields: [
      ...(current.phone
        ? [
            {
              name: 'phoneOptOut',
              label: `SMS and WhatsApp to ${current.phone}`,
              options: SEND,
              defaultValue: String(current.phoneOptOut),
            },
          ]
        : []),
      ...(current.email
        ? [
            {
              name: 'emailOptOut',
              label: `E-mail to ${current.email}`,
              options: SEND,
              defaultValue: String(current.emailOptOut),
            },
          ]
        : []),
      {
        name: 'language',
        label: 'Language of messages',
        optional: true,
        options: [
          { value: '', label: 'Workspace default' },
          ...LANGUAGES.map((l) => ({ value: l.code, label: l.label })),
        ],
        defaultValue: current.language ?? '',
        hint:
          current.phone || current.email
            ? undefined
            : 'This customer has no mobile number or e-mail yet: add one with Edit to send messages.',
      },
    ],
    run: async (values, key) => {
      await request(
        path,
        {
          phoneOptOut: values.phoneOptOut === 'true',
          emailOptOut: values.emailOptOut === 'true',
          language: values.language || null,
        },
        key,
      );
      await onDone?.();
    },
  });
}
