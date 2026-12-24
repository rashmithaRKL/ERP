import type { QueryClient } from '@tanstack/react-query';
import type { Workspace } from '../../app/workspace';
import { lookupField, selectField } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { labelState, text } from '../../lib/format';
import { INVENTORY } from '../inventory/api';
import { statusMoves } from './serials';

const yesNo = [
  { value: 'true', label: 'Yes' },
  { value: 'false', label: 'No' },
];

/** Item types that may be serial-tracked (stocked types with a whole-piece base unit). */
export const UNTRACKABLE_TYPES = ['SERVICE', 'NON_STOCK', 'DIGITAL', 'KIT', 'MADE_TO_ORDER'];

/** Why an item cannot be switched to serial tracking ('' when it can). */
export function trackingBlocker(item: Row): string {
  if (UNTRACKABLE_TYPES.includes(text(item.type)))
    return 'Only stocked items can be serial-tracked (not services, non-stock, digital, kit or made-to-order items).';
  if (text(item.uom) !== 'pcs') return 'Serial tracking needs a whole-piece base unit (pcs).';
  return '';
}

/** The body of `POST /serials/items/{id}/settings` from the form's values; throws a readable error on a rule. */
export function settingsBody(values: Record<string, string>) {
  const months = values.warrantyMonths?.trim() ? Number(values.warrantyMonths) : null;
  const type = values.warrantyType || null;
  if (months !== null && (!Number.isInteger(months) || months < 1 || months > 120))
    throw new Error('Warranty months must be a whole number from 1 to 120.');
  if ((months === null) !== (type === null))
    throw new Error('Give both the warranty months and who gives the warranty, or neither.');
  return {
    serialTracked: values.serialTracked === 'true',
    serialFormat: values.serialFormat === 'IMEI' ? 'IMEI' : 'ANY',
    warrantyMonths: months,
    warrantyType: type,
  };
}

/** V112: serial tracking, serial format and warranty terms of an item (PLANNER). */
export function editSerialSettings({ openForm }: Workspace, item: Row, qc: QueryClient) {
  openForm({
    title: `Serials & warranty of ${text(item.sku)}`,
    description:
      'Tracked items need one serial per unit when stock is received, transferred, sold or returned. Warranty terms apply to sales from now on.',
    submit: 'Save serial settings',
    fields: [
      selectField('serialTracked', 'Track serial numbers', yesNo, item.serial_tracked ? 'true' : 'false'),
      {
        ...selectField(
          'serialFormat',
          'Serial format',
          [
            { value: 'ANY', label: 'Any serial (letters, digits, . _ / -)' },
            { value: 'IMEI', label: 'IMEI (15 digits with check digit)' },
          ],
          text(item.serial_format) || 'ANY',
        ),
        hint: 'The format changes only while the item has no registered units.',
      },
      {
        name: 'warrantyMonths',
        label: 'Warranty (months)',
        type: 'number',
        min: '1',
        step: '1',
        optional: true,
        defaultValue: item.warranty_months == null ? '' : text(item.warranty_months),
        hint: 'Empty: no warranty is registered on sale.',
      },
      {
        ...selectField(
          'warrantyType',
          'Warranty given by',
          [
            { value: '', label: 'No warranty' },
            { value: 'SELLER', label: 'Seller (this business)' },
            { value: 'MANUFACTURER', label: 'Manufacturer' },
          ],
          text(item.warranty_type),
        ),
        optional: true,
      },
    ],
    run: async (values, key) => {
      const result = await request(`/serials/items/${item.id}/settings`, settingsBody(values), key);
      await qc.invalidateQueries({ queryKey: [INVENTORY] });
      await qc.invalidateQueries({ queryKey: ['items'] });
      return result;
    },
  });
}

/**
 * V122: "Each unit has its own barcode" switches serial tracking on (any serial format, warranty terms kept). The units
 * already in stock then need a code each: the Unit barcodes panel offers to generate them.
 */
export function turnOnUnitBarcodes({ openForm, notify }: Workspace, item: Row, qc: QueryClient) {
  const stock = Number(item.on_hand ?? 0);
  openForm({
    title: `Each unit of ${text(item.sku)} has its own barcode`,
    description:
      'Every unit gets a barcode of its own, like a serial number, and each code sells once at the till. ' +
      (stock > 0
        ? `The ${stock} ${text(item.uom)} already in stock need a code each: scan the labels they carry or generate codes next. `
        : '') +
      "Scanning the product's own barcode at the till then asks which unit it is. A pickup order cannot hold the product.",
    submit: 'Turn on unit barcodes',
    fields: [],
    run: async (_values, key) => {
      const result = await request(
        `/serials/items/${item.id}/settings`,
        {
          serialTracked: true,
          serialFormat: 'ANY',
          warrantyMonths: item.warranty_months ?? null,
          warrantyType: item.warranty_type ?? null,
        },
        key,
      );
      await qc.invalidateQueries({ queryKey: [INVENTORY] });
      await qc.invalidateQueries({ queryKey: ['items'] });
      notify(
        stock > 0
          ? `Unit barcodes are on for ${text(item.sku)}. Give the ${stock} ${text(item.uom)} in stock their codes in Unit barcodes.`
          : `Unit barcodes are on for ${text(item.sku)}.`,
      );
      return result;
    },
  });
}

/** Inspection, defect and scrap of one unit (`POST /serials/units/{id}/status`). */
export function changeUnitStatus({ openForm }: Workspace, unit: Row, mayScrap: boolean, qc: QueryClient) {
  const moves = statusMoves(text(unit.status), { scrap: mayScrap });
  const labels: Record<string, string> = {
    IN_STOCK: unit.status === 'RETURNED' ? 'In stock: inspected, resellable' : 'In stock: sellable again',
    DEFECTIVE: 'Defective: kept, not sellable',
    SCRAPPED: 'Scrapped (final)',
  };
  openForm({
    title: `Change status of ${text(unit.serial)}`,
    description:
      'Stock quantities do not change here: write a scrapped unit off with an inventory adjustment.',
    submit: 'Change status',
    fields: [
      selectField(
        'status',
        `New status (now ${labelState(text(unit.status)).toLowerCase()})`,
        moves.map((m) => ({ value: m, label: labels[m] })),
        moves[0],
      ),
      { name: 'note', label: 'Note', type: 'textarea', hint: 'At least 3 characters, e.g. what was found.' },
    ],
    run: async (values, key) => {
      if (values.note.trim().length < 3) throw new Error('Write a note of at least 3 characters.');
      const result = await request(
        `/serials/units/${unit.id}/status`,
        { status: values.status, note: values.note.trim() },
        key,
      );
      await qc.invalidateQueries({ queryKey: [INVENTORY] });
      return result;
    },
  });
}

/** Links an active warranty to a customer partner, or to a walk-in's name and phone. */
export function linkWarrantyCustomer({ openForm }: Workspace, warranty: Row, qc: QueryClient) {
  openForm({
    title: `Warranty customer of ${text(warranty.serial)}`,
    description: 'Choose a customer, or give a walk-in customer’s name and phone.',
    submit: 'Link customer',
    fields: [
      {
        ...lookupField(
          'customerId',
          'Customer',
          'partners',
          { type: 'CUSTOMER' },
          'customers',
          text(warranty.customer_id),
        ),
        optional: true,
      },
      {
        name: 'customerName',
        label: 'Walk-in name',
        optional: true,
        defaultValue: warranty.customer_id ? '' : text(warranty.customer_name),
      },
      {
        name: 'customerPhone',
        label: 'Phone',
        optional: true,
        defaultValue: text(warranty.customer_phone),
      },
    ],
    run: async (values, key) => {
      const name = values.customerName?.trim() || null;
      const phone = values.customerPhone?.trim() || null;
      if (!values.customerId && !name) throw new Error('Choose a customer or enter a walk-in name.');
      if (name && name.length > 120) throw new Error('The name has at most 120 characters.');
      if (phone && (phone.length < 3 || phone.length > 30))
        throw new Error('The phone has 3 to 30 characters.');
      const result = await request(
        `/serials/warranties/${warranty.id}/customer`,
        { customerId: values.customerId || null, customerName: name, customerPhone: phone },
        key,
      );
      await qc.invalidateQueries({ queryKey: [INVENTORY] });
      return result;
    },
  });
}
