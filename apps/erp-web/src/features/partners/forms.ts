import type { Workspace } from '../../app/workspace';
import type { Field } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { num, text } from '../../lib/format';

type Kind = 'CUSTOMER' | 'SUPPLIER';

const value = (x: unknown) => (x === null || x === undefined ? undefined : text(x));
const orNull = (x: string | undefined) => (x && x.trim() ? x.trim() : null);

/** EP-1c: only finance and administrators set or change a customer's credit limit. */
const setsCreditLimit = (workspace: Workspace) => workspace.can('FINANCE');

function fields(kind: Kind, partner: Row | undefined, creditLimit: boolean): Field[] {
  const list: Field[] = [
    { name: 'name', label: 'Company name', defaultValue: value(partner?.name) },
    {
      name: 'email',
      label: 'Contact email',
      type: 'email',
      optional: true,
      defaultValue: value(partner?.email),
    },
    { name: 'phone', label: 'Phone', optional: true, defaultValue: value(partner?.phone) },
    { name: 'taxId', label: 'Tax ID / VAT number', optional: true, defaultValue: value(partner?.tax_id) },
    {
      name: 'paymentDays',
      label: 'Payment terms (days)',
      type: 'number',
      min: '0',
      step: '1',
      defaultValue: value(partner?.payment_days) ?? '30',
      hint: 'Net days from invoice, 0–365.',
    },
  ];
  if (kind === 'CUSTOMER' && creditLimit)
    list.push({
      name: 'creditLimit',
      label: 'Credit limit (LKR)',
      type: 'number',
      min: '0',
      step: '0.01',
      optional: true,
      defaultValue: partner?.credit_limit == null ? undefined : String(num(partner.credit_limit)),
      hint: 'Open receivables plus open orders above the limit warn or block, as the credit policy says.',
    });
  if (partner)
    list.push({
      name: 'active',
      label: 'Status',
      options: [
        { value: 'true', label: 'Active — available on new documents' },
        { value: 'false', label: 'Inactive — existing documents only' },
      ],
      defaultValue: partner.active === false ? 'false' : 'true',
    });
  list.push(
    {
      name: 'billingAddress',
      label: 'Billing address',
      type: 'textarea',
      optional: true,
      defaultValue: value(partner?.billing_address),
    },
    {
      name: 'shippingAddress',
      label: kind === 'CUSTOMER' ? 'Shipping address' : 'Pickup / dispatch address',
      type: 'textarea',
      optional: true,
      defaultValue: value(partner?.shipping_address),
    },
  );
  return list;
}

/** `creditLimit`: the form's value, or the current limit when the form does not show the field. */
function body(v: Record<string, string>, partner?: Row) {
  const limit =
    'creditLimit' in v
      ? orNull(v.creditLimit)
      : partner?.credit_limit == null
        ? null
        : text(partner.credit_limit);
  return {
    name: v.name.trim(),
    email: orNull(v.email),
    phone: orNull(v.phone),
    billingAddress: orNull(v.billingAddress),
    shippingAddress: orNull(v.shippingAddress),
    taxId: orNull(v.taxId),
    paymentDays: Number(v.paymentDays || 0),
    creditLimit: limit,
  };
}

/** "Add customer" / "Add supplier" (Sales, Purchasing). `onDone` refreshes page-owned queries. */
export function createPartner(workspace: Workspace, kind: Kind, onDone?: () => unknown) {
  const limit = setsCreditLimit(workspace);
  workspace.openForm({
    title: kind === 'CUSTOMER' ? 'Add customer' : 'Add supplier',
    description:
      kind === 'CUSTOMER' && !limit
        ? 'Create a business partner in your organization. Finance or an administrator sets the credit limit.'
        : 'Create a business partner in your organization.',
    fields: fields(kind, undefined, limit),
    submit: kind === 'CUSTOMER' ? 'Add customer' : 'Add supplier',
    run: async (values, key) => {
      const b = body(values);
      const result = await request(
        '/partners',
        {
          name: b.name,
          type: kind,
          email: b.email,
          paymentDays: b.paymentDays,
          phone: b.phone,
          billingAddress: b.billingAddress,
          shippingAddress: b.shippingAddress,
          taxId: b.taxId,
          creditLimit: b.creditLimit,
        },
        key,
      );
      await onDone?.();
      return result;
    },
  });
}

/** Edit a customer or supplier, including deactivation (inactive partners cannot be used on new documents). */
export function editPartner(workspace: Workspace, partner: Row, onDone?: () => unknown) {
  const kind = partner.type === 'SUPPLIER' ? 'SUPPLIER' : 'CUSTOMER';
  const limit = setsCreditLimit(workspace);
  workspace.openForm({
    title: `Edit ${kind === 'CUSTOMER' ? 'customer' : 'supplier'}`,
    description:
      kind === 'CUSTOMER' && !limit
        ? `${text(partner.name)} · changes are audited. The credit limit is set by finance or an administrator.`
        : `${text(partner.name)} · changes are audited.`,
    fields: fields(kind, partner, limit),
    submit: 'Save changes',
    run: async (values, key) => {
      const result = await request(
        `/partners/${partner.id}`,
        { ...body(values, partner), active: values.active !== 'false' },
        key,
      );
      await onDone?.();
      return result;
    },
  });
}
