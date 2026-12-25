import { createElement } from 'react';
import type { Workspace } from '../../app/workspace';
import { lookupField, qtyField, selectField } from '../../components';
import type { Field } from '../../components';
import { FORM_QUEUED } from '../../components/FormDialog';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { num, text } from '../../lib/format';
import {
  compact,
  formatAttributes,
  isStockedType,
  itemTypeHints,
  itemTypeLabels,
  itemTypes,
  neverPurchasedTypes,
  parseAttributes,
  storageConditions,
  storageLabels,
  unitKinds,
} from './itemMaster';
import type { FamilyDetail, ItemDetail } from './itemMaster';
import { ImageField } from './ItemImagePicker';
import { hasModule } from '../subscription/modules';
import type { QuickLists } from './quickProduct';

type Lists = { units: Row[]; categories: Row[] };

async function lists(): Promise<Lists> {
  const [units, categories] = await Promise.all([
    request<{ items: Row[] }>('/units'),
    request<{ items: Row[] }>('/item-categories'),
  ]);
  return { units: units.items, categories: categories.items };
}

const unitOptions = (units: Row[], keep?: unknown) =>
  units
    .filter((u) => u.active || u.code === keep)
    .map((u) => ({ value: text(u.code), label: `${text(u.name)} (${text(u.code)})` }));

const categoryOptions = (categories: Row[], keep?: unknown) =>
  categories.filter((c) => c.active || c.id === keep).map((c) => ({ value: c.id, label: text(c.path) }));

const typeOptions = itemTypes.map((t) => ({ value: t, label: `${itemTypeLabels[t]}: ${itemTypeHints[t]}` }));
const storageOptions = storageConditions.map((c) => ({ value: c, label: storageLabels[c] }));
const yesNo = [
  { value: 'true', label: 'Yes' },
  { value: 'false', label: 'No' },
];
const serviceLike = (type: string) => ['SERVICE', 'NON_STOCK', 'DIGITAL'].includes(type);

const description = (value?: unknown): Field => ({
  name: 'description',
  label: 'Description',
  type: 'textarea',
  optional: true,
  defaultValue: text(value),
});

/**
 * "New item" (page heading action and Products page), in two steps: the type first, then the fields that type uses
 * (V104). Stocked types get cost, planning and supplier fields; services, non-stock and digital items no planning;
 * kits a whole-number unit and no cost (their cost comes from the components, set in the item drawer); made-to-order
 * items an estimated cost only.
 */
export async function createItem(workspace: Workspace) {
  const { openForm, notify } = workspace;
  if (!hasModule(workspace.user, 'MANUFACTURING')) return createShopProduct(workspace);
  let data: Lists;
  try {
    data = await lists();
  } catch (e) {
    notify((e as Error).message);
    return;
  }
  openForm({
    title: 'Create product or material',
    description: 'Choose what kind of item this is. The next step shows the fields that type uses.',
    submit: 'Continue',
    fields: [selectField('type', 'Item type', typeOptions, 'FINISHED_GOOD')],
    run: (values) => {
      // The first dialog closes when this resolves; the second opens right after.
      setTimeout(() => createItemOfType(workspace, data, values.type));
      return Promise.resolve(FORM_QUEUED);
    },
  });
}

/**
 * A shop without manufacturing (Choice Of Collection): one big "Add product" screen, barcode first, saved straight onto the till
 * (`QuickProductDialog`, loaded on demand). The type defaults to a finished good and sits under "More options".
 */
async function createShopProduct(workspace: Workspace) {
  const { openForm, notify, can, user, data: state } = workspace;
  const pos = hasModule(user, 'POS') && can('SALES');
  let quick: QuickLists;
  let Dialog: typeof import('./QuickProductDialog').QuickProductDialog;
  try {
    const [base, registers, taxCodes, module] = await Promise.all([
      lists(),
      pos
        ? request<{ items: Row[]; warehouses?: Row[] }>('/pos/registers').catch(() => undefined)
        : Promise.resolve(undefined),
      pos
        ? request<{ items: Row[] }>('/tax/codes').catch(() => ({ items: [] }))
        : Promise.resolve({ items: [] }),
      import('./QuickProductDialog'),
    ]);
    Dialog = module.QuickProductDialog;
    const warehouses = (
      registers?.warehouses?.length ? registers.warehouses : (state?.warehouses ?? [])
    ).filter((w) => w.active !== false);
    const register = registers?.items.find(
      (r) => r.active !== false && warehouses.some((w) => w.id === r.warehouse_id),
    );
    quick = {
      ...base,
      warehouses,
      defaultWarehouseId: text(register?.warehouse_id) || text(warehouses[0]?.id),
      taxCodes: taxCodes.items,
    };
  } catch (e) {
    notify((e as Error).message);
    return;
  }
  openForm({
    title: 'Add product',
    fields: [],
    run: () => Promise.resolve(FORM_QUEUED),
    render: ({ onClose, blocked }) =>
      createElement(Dialog, {
        lists: quick,
        can: { price: pos, stock: can('WAREHOUSE', 'PLANNER') },
        blocked,
        onClose,
      }),
  });
}

function createItemOfType({ openForm }: Workspace, data: Lists, type: string) {
  const stocked = isStockedType(type);
  const kit = type === 'KIT';
  const purchasable = !neverPurchasedTypes.includes(type);
  const units = kit ? data.units.filter((u) => num(u.decimals) === 0) : data.units;
  const fields: Field[] = [
    { name: 'sku', label: 'Unique SKU' },
    { name: 'name', label: 'Item name' },
    selectField('uom', kit ? 'Base unit (whole kits)' : 'Base unit', unitOptions(units), 'pcs'),
    {
      ...selectField('categoryId', 'Category or subcategory', categoryOptions(data.categories)),
      optional: true,
    },
    { name: 'brand', label: 'Brand', optional: true },
    ...(kit
      ? []
      : [
          {
            ...qtyField(
              'standardCost',
              type === 'MADE_TO_ORDER' || serviceLike(type)
                ? 'Estimated cost (LKR)'
                : 'Standard unit cost (LKR)',
              '0',
            ),
            min: '0',
          },
        ]),
    ...(stocked
      ? [
          { ...qtyField('reorderLevel', 'Minimum (safety stock)', '0'), min: '0' },
          {
            ...qtyField('reorderPoint', 'Reorder point'),
            min: '0',
            optional: true,
            hint: 'Reorder when stock falls to this level; empty reorders at the minimum.',
          },
          { ...qtyField('reorderQuantity', 'Reorder quantity', '0'), min: '0', optional: true },
          {
            name: 'leadTimeDays',
            label: 'Lead time (days)',
            type: 'number',
            min: '0',
            step: '1',
            defaultValue: '0',
            optional: true,
          },
        ]
      : []),
    ...(purchasable
      ? [
          {
            ...lookupField(
              'primarySupplierId',
              'Primary supplier',
              'partners',
              { type: 'SUPPLIER', active: true },
              'suppliers',
            ),
            optional: true,
          },
          { name: 'supplierSku', label: "Supplier's SKU", optional: true },
          selectField('purchasable', 'Purchasable', yesNo, 'true'),
        ]
      : []),
    selectField('storageCondition', 'Storage', storageOptions, 'AMBIENT'),
    selectField('soldAtPos', 'Sold at the till', yesNo, 'true'),
    description(),
    {
      name: 'image',
      label: 'Product photo',
      optional: true,
      control: createElement(ImageField, { name: 'image', label: 'Product photo' }),
    },
  ];
  openForm({
    title: `New ${itemTypeLabels[type].toLowerCase()}`,
    description: kit
      ? 'Add the components (stocked items) in the item drawer after creating the kit; selling it issues them.'
      : type === 'MADE_TO_ORDER'
        ? 'Made-to-order items keep no finished stock: the till books them as cake orders and posts revenue and tax at collection.'
        : stocked
          ? 'Stock is kept in the base unit. Purchase and sales units (bags, boxes, packs) are added as conversions after creation.'
          : 'This item keeps no stock: sales post revenue and tax only.',
    submit: 'Create item',
    fields,
    run: async ({ image, ...values }, key) => {
      const created = await request<{ id: string }>(
        '/items',
        {
          type,
          standardCost: '0',
          reorderLevel: '0',
          ...compact(values),
          soldAtPos: values.soldAtPos !== 'false',
          purchasable: purchasable && values.purchasable !== 'false',
        },
        key,
      );
      // MB-6g: the photo follows the new item under a key of its own, so a retry repeats neither.
      if (image) await request(`/items/${created.id}/image`, { image }, `${key}-photo`);
      return created;
    },
  });
}

/** V104: change the item's type while it has no stock, documents, open orders or kit links. */
export function changeItemType({ openForm }: Workspace, detail: ItemDetail) {
  const item = detail.item;
  const current = text(item.type);
  openForm({
    title: `Change the type of ${text(item.sku)}`,
    description:
      'The type can change only until the item has stock, documents or postings. A type without stock clears the planning levels, and finished goods, kits and made-to-order items are never purchasable; the change and these effects are recorded in the item history.',
    submit: 'Change type',
    fields: [
      selectField(
        'type',
        'New type',
        typeOptions.filter((o) => o.value !== current),
        itemTypes.find((t) => t !== current),
      ),
    ],
    run: (values, key) => request(`/items/${item.id}/type`, { type: values.type }, key),
  });
}

/** V104: brand, supplier, storage, reorder point and till and purchase availability (full replacement). */
export function editRetail({ openForm }: Workspace, detail: ItemDetail) {
  const item = detail.item;
  const type = text(item.type);
  const purchasable = !neverPurchasedTypes.includes(type);
  const fields: Field[] = [
    { name: 'brand', label: 'Brand', optional: true, defaultValue: text(item.brand) },
    ...(purchasable
      ? [
          {
            ...lookupField(
              'primarySupplierId',
              'Primary supplier',
              'partners',
              { type: 'SUPPLIER' },
              'suppliers',
              text(item.primary_supplier_id),
            ),
            optional: true,
          },
          {
            name: 'supplierSku',
            label: "Supplier's SKU",
            optional: true,
            defaultValue: text(item.supplier_sku),
          },
        ]
      : []),
    selectField('storageCondition', 'Storage', storageOptions, text(item.storage_condition) || 'AMBIENT'),
    ...(isStockedType(type)
      ? [
          {
            ...qtyField(
              'reorderPoint',
              `Reorder point (${text(item.uom)})`,
              item.reorder_point == null ? '' : text(num(item.reorder_point)),
            ),
            min: '0',
            optional: true,
            hint: `Not below the safety stock (${text(num(item.reorder_level))}); empty reorders at the safety stock.`,
          },
        ]
      : []),
    selectField('soldAtPos', 'Sold at the till', yesNo, item.sold_at_pos === false ? 'false' : 'true'),
    ...(purchasable
      ? [selectField('purchasable', 'Purchasable', yesNo, item.purchasable === false ? 'false' : 'true')]
      : []),
  ];
  openForm({
    title: `Retail details of ${text(item.sku)}`,
    description: purchasable
      ? 'Shown on the till catalog and used for reordering. Items not sold at the till are hidden there and refused at checkout.'
      : `A ${itemTypeLabels[type].toLowerCase()} is made or assembled here, so it is never purchased.`,
    submit: 'Save retail details',
    fields,
    run: (values, key) =>
      request(
        `/items/${item.id}/retail`,
        {
          brand: values.brand?.trim() || null,
          primarySupplierId: values.primarySupplierId || null,
          supplierSku: values.supplierSku?.trim() || null,
          storageCondition: values.storageCondition,
          reorderPoint: values.reorderPoint ? values.reorderPoint : null,
          soldAtPos: values.soldAtPos !== 'false',
          purchasable: purchasable && values.purchasable !== 'false',
        },
        key,
      ),
  });
}

/** Edit an item. Locked fields (SKU, base unit) are kept and explained instead of offered. */
export async function editItem(workspace: Workspace, detail: ItemDetail) {
  const { openForm, notify } = workspace;
  let data: Lists;
  try {
    data = await lists();
  } catch (e) {
    notify((e as Error).message);
    return;
  }
  const item = detail.item;
  const locked = detail.usage.skuLocked;
  const fields: Field[] = [
    ...(locked ? [] : [{ name: 'sku', label: 'SKU', defaultValue: text(item.sku) }]),
    { name: 'name', label: 'Item name', defaultValue: text(item.name) },
    ...(locked ? [] : [selectField('uom', 'Base unit', unitOptions(data.units, item.uom), text(item.uom))]),
    {
      ...selectField(
        'categoryId',
        'Category',
        categoryOptions(data.categories, item.category_id),
        text(item.category_id),
      ),
      optional: true,
    },
    { ...qtyField('standardCost', 'Standard unit cost (LKR)', text(num(item.standard_cost))), min: '0' },
    // V104: items without stock keep no planning levels.
    ...(isStockedType(item.type)
      ? [
          {
            ...qtyField('reorderLevel', `Safety stock (${text(item.uom)})`, text(num(item.reorder_level))),
            min: '0',
          },
          {
            ...qtyField(
              'reorderQuantity',
              `Reorder quantity (${text(item.uom)})`,
              text(num(item.reorder_qty)),
            ),
            min: '0',
          },
          {
            name: 'leadTimeDays',
            label: 'Lead time (days)',
            type: 'number',
            min: '0',
            step: '1',
            defaultValue: text(item.lead_time_days),
          },
        ]
      : []),
    description(item.description),
  ];
  openForm({
    title: `Edit ${text(item.sku)}`,
    description: locked
      ? `SKU ${text(item.sku)} and base unit ${text(item.uom)} are locked because this item already has stock movements or document references. A new standard cost only affects estimates and new order snapshots.`
      : 'A new standard cost only affects estimates and new order snapshots; posted stock and order values never change.',
    submit: 'Save changes',
    fields,
    run: (values, key) =>
      request(
        `/items/${item.id}`,
        {
          sku: text(item.sku),
          uom: text(item.uom),
          description: '',
          categoryId: null,
          reorderLevel: '0',
          reorderQuantity: '0',
          leadTimeDays: text(item.lead_time_days) || '0',
          ...compact(values),
        },
        key,
      ),
  });
}

/** Add or change an item conversion (1 unit = factor × base unit). */
export async function editConversion(workspace: Workspace, detail: ItemDetail, existing?: Row) {
  const { openForm, notify } = workspace;
  const item = detail.item;
  const base = text(item.uom);
  let units: Row[];
  try {
    units = (await request<{ items: Row[] }>('/units')).items;
  } catch (e) {
    notify((e as Error).message);
    return;
  }
  const baseUnit = units.find((u) => u.code === base);
  const taken = new Set(detail.conversions.map((c) => text(c.unit_code)));
  const choices = units.filter(
    (u) =>
      u.active &&
      u.code !== base &&
      !taken.has(text(u.code)) &&
      !(u.ratio != null && baseUnit?.ratio != null && u.kind === baseUnit.kind),
  );
  const usage = existing
    ? existing.purchase && existing.sales
      ? 'both'
      : existing.purchase
        ? 'purchase'
        : existing.sales
          ? 'sales'
          : 'none'
    : 'both';
  openForm({
    title: existing ? `Edit ${text(existing.unit_code)} conversion` : 'Add unit conversion',
    description: `How many ${base} one unit holds for ${text(item.sku)}. Units of the same kind with a fixed ratio (g, t) convert automatically. Documents keep the base quantity they posted.`,
    submit: existing ? 'Save conversion' : 'Add conversion',
    fields: [
      ...(existing
        ? []
        : [
            selectField(
              'unit',
              'Alternate unit',
              choices.map((u) => ({ value: text(u.code), label: `${text(u.name)} (${text(u.code)})` })),
            ),
          ]),
      {
        ...qtyField('factor', `${base} in one unit`, existing ? text(num(existing.factor)) : undefined),
        min: '0.000000000001',
        step: '0.000000000001',
        hint: 'e.g. 25 for a 25 kg bag, 50 for a box of 50 pcs',
      },
      selectField(
        'usage',
        'Use on documents',
        [
          { value: 'both', label: 'Purchasing and sales' },
          { value: 'purchase', label: 'Purchasing only' },
          { value: 'sales', label: 'Sales only' },
          { value: 'none', label: 'Internal only (counting, scanning)' },
        ],
        usage,
      ),
    ],
    run: (values, key) =>
      request(
        `/items/${item.id}/conversions`,
        {
          unit: existing ? text(existing.unit_code) : values.unit,
          factor: values.factor,
          purchase: values.usage === 'both' || values.usage === 'purchase',
          sales: values.usage === 'both' || values.usage === 'sales',
        },
        key,
      ),
  });
}

export function addBarcode({ openForm }: Workspace, detail: ItemDetail, generated?: string) {
  const item = detail.item;
  openForm({
    title: generated ? 'Generate internal barcode' : 'Add barcode',
    description: `Barcodes are unique across your organization. A barcode can scan as one ${text(item.uom)} or as one of the item's alternate units (a carton barcode = one box).`,
    submit: 'Add barcode',
    fields: [
      {
        name: 'barcode',
        label: 'Barcode',
        hint: 'EAN/UPC/GTIN or an internal code, no spaces',
        defaultValue: generated,
      },
      selectField(
        'unit',
        'One scan equals',
        [
          { value: 'BASE', label: `1 ${text(item.uom)} (base unit)` },
          ...detail.units
            .filter((u) => u.source !== 'BASE')
            .map((u) => ({ value: u.code, label: `1 ${u.code} = ${num(u.factor)} ${text(item.uom)}` })),
        ],
        'BASE',
      ),
    ],
    run: (values, key) =>
      request(
        `/items/${item.id}/barcodes`,
        { barcode: values.barcode.trim(), unit: values.unit === 'BASE' ? null : values.unit },
        key,
      ),
  });
}

export function createCategory({ openForm }: Workspace, categories: Row[], parent?: Row) {
  openForm({
    title: parent ? `New category under ${text(parent.name)}` : 'New item category',
    submit: 'Create category',
    fields: [
      { name: 'name', label: 'Category name' },
      {
        ...selectField('parentId', 'Parent category', categoryOptions(categories), parent?.id),
        optional: true,
      },
      { name: 'description', label: 'Description', type: 'textarea', optional: true },
    ],
    run: (values, key) => request('/item-categories', compact(values), key),
  });
}

export function editCategory({ openForm }: Workspace, categories: Row[], category: Row) {
  openForm({
    title: `Edit ${text(category.name)}`,
    description: 'Items keep an inactive category, but it can no longer be chosen for new items.',
    submit: 'Save category',
    fields: [
      { name: 'name', label: 'Category name', defaultValue: text(category.name) },
      {
        ...selectField(
          'parentId',
          'Parent category',
          categoryOptions(
            categories.filter((c) => c.id !== category.id),
            category.parent_id,
          ),
          text(category.parent_id),
        ),
        optional: true,
      },
      selectField(
        'active',
        'Status',
        [
          { value: 'true', label: 'Active' },
          { value: 'false', label: 'Inactive' },
        ],
        String(!!category.active),
      ),
      {
        name: 'description',
        label: 'Description',
        type: 'textarea',
        optional: true,
        defaultValue: text(category.description),
      },
    ],
    run: (values, key) =>
      request(`/item-categories/${category.id}`, { parentId: null, ...compact(values) }, key),
  });
}

export function createUnit({ openForm }: Workspace) {
  openForm({
    title: 'New unit of measure',
    description:
      'Package units (box, bag, roll) get their size per item as a conversion. Other kinds may declare a fixed size in their reference unit (kg, l, m, m², pcs) to convert automatically.',
    submit: 'Create unit',
    fields: [
      { name: 'code', label: 'Code', hint: 'Letters and digits, e.g. lb, ctn' },
      { name: 'name', label: 'Name' },
      selectField(
        'kind',
        'Kind',
        unitKinds.map((k) => ({ value: k, label: k.charAt(0) + k.slice(1).toLowerCase() })),
        'PACKAGE',
      ),
      {
        name: 'decimals',
        label: 'Decimal places',
        type: 'number',
        min: '0',
        step: '1',
        defaultValue: '0',
      },
      {
        ...qtyField('ratio', 'Size in reference unit'),
        min: '0.000000000001',
        step: '0.000000000001',
        optional: true,
        hint: 'e.g. 0.45359237 for lb (kg). Leave empty for package units',
      },
    ],
    run: (values, key) => request('/units', compact(values), key),
  });
}

export function editUnit({ openForm }: Workspace, unit: Row) {
  const used = num(unit.base_items) + num(unit.conversions) > 0;
  openForm({
    title: `Edit ${text(unit.code)}`,
    description: used
      ? 'Precision is fixed because items already use this unit. Inactive units stay on existing items but cannot be chosen again.'
      : undefined,
    submit: 'Save unit',
    fields: [
      { name: 'name', label: 'Name', defaultValue: text(unit.name) },
      {
        name: 'decimals',
        label: 'Decimal places',
        type: 'number',
        min: '0',
        step: '1',
        defaultValue: text(unit.decimals),
      },
      selectField(
        'active',
        'Status',
        [
          { value: 'true', label: 'Active' },
          { value: 'false', label: 'Inactive' },
        ],
        String(!!unit.active),
      ),
    ],
    run: (values, key) => request(`/units/${unit.code}`, values, key),
  });
}

const attributesField = (value = ''): Field => ({
  name: 'attributes',
  label: 'Attributes (one per line)',
  type: 'textarea',
  defaultValue: value || 'Size: 500ml, 1L\nColour: Clear, Blue',
  hint: 'Name: value, value… — up to 5 attributes',
});

/** New variant family: the template is not stocked; its variants are generated as ordinary items. */
export async function createFamily(workspace: Workspace) {
  const { openForm, notify } = workspace;
  let data: Lists;
  try {
    data = await lists();
  } catch (e) {
    notify((e as Error).message);
    return;
  }
  openForm({
    title: 'New variant family',
    description:
      'A family defines the shared type, base unit and attributes. Each variant becomes a normal item with its own SKU, cost and stock.',
    submit: 'Create family',
    fields: [
      { name: 'code', label: 'Family code', hint: 'e.g. BTL-PET' },
      { name: 'name', label: 'Family name' },
      selectField('type', 'Item type', typeOptions, 'FINISHED_GOOD'),
      selectField('uom', 'Base unit', unitOptions(data.units), 'pcs'),
      { ...selectField('categoryId', 'Category', categoryOptions(data.categories)), optional: true },
      attributesField(),
      description(),
    ],
    run: (values, key) =>
      request('/item-templates', { ...compact(values), attributes: parseAttributes(values.attributes) }, key),
  });
}

export async function editFamily(workspace: Workspace, family: FamilyDetail) {
  const { openForm, notify } = workspace;
  let data: Lists;
  try {
    data = await lists();
  } catch (e) {
    notify((e as Error).message);
    return;
  }
  const t = family.template;
  openForm({
    title: `Edit ${text(t.code)}`,
    description: family.variants.length
      ? 'Variants exist, so attribute names are fixed and used values must stay. You can add new values at any time.'
      : undefined,
    submit: 'Save family',
    fields: [
      { name: 'name', label: 'Family name', defaultValue: text(t.name) },
      {
        ...selectField(
          'categoryId',
          'Category',
          categoryOptions(data.categories, t.category_id),
          text(t.category_id),
        ),
        optional: true,
      },
      attributesField(formatAttributes(t.attributes)),
      description(t.description),
    ],
    run: (values, key) =>
      request(
        `/item-templates/${t.id}`,
        { categoryId: null, ...compact(values), attributes: parseAttributes(values.attributes) },
        key,
      ),
  });
}
