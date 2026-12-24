import { useEffect, useRef, useState } from 'react';
import type { FormEvent, ReactNode, RefObject } from 'react';
import { useNavigate } from 'react-router-dom';
import { useQueryClient } from '@tanstack/react-query';
import { CircleCheck, LoaderCircle, Printer, ScanBarcode, Sparkles, TriangleAlert } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Overlay } from '../../components/Overlay';
import { newRequestKey } from '../../lib/idempotency';
import type { Row } from '../../lib/api';
import { text } from '../../lib/format';
import { cleanCode } from '../pos/scanner';
import { useScanField } from '../pos/useScanField';
import { freeStoreBarcode } from './labelPrinting';
import { ProductLabelDialog } from './ProductLabelDialog';
import { ImagePicker } from './ItemImagePicker';
import { isStockedType, itemTypeHints, itemTypeLabels, storageConditions, storageLabels } from './itemMaster';
import {
  SHOP_TYPES,
  barcodeKeyDown,
  checkBarcode,
  draftProblem,
  emptyDraft,
  nextDraft,
  saveQuickProduct,
  savedSummary,
} from './quickProduct';
import type { BarcodeCheck, Draft, QuickAbilities, QuickLists, SaveResult } from './quickProduct';
import './quick-product.css';

/** The big one-screen "Add product" dialog for a shop (no manufacturing module); see `quickProduct.ts`. */
export function QuickProductDialog({
  lists,
  can,
  blocked,
  onClose,
}: {
  lists: QuickLists;
  can: QuickAbilities;
  blocked?: string;
  onClose: () => void;
}) {
  const { notify, refresh } = useWorkspace();
  const qc = useQueryClient();
  const navigate = useNavigate();
  const [draft, setDraft] = useState<Draft>(() => emptyDraft(lists));
  const [barcode, setBarcode] = useState<BarcodeCheck>({ state: 'idle' });
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');
  const [saved, setSaved] = useState<SaveResult>();
  const [generating, setGenerating] = useState(false);
  const [printing, setPrinting] = useState(false);
  const key = useRef(newRequestKey());
  const barcodeRef = useRef<HTMLInputElement>(null);
  const nameRef = useRef<HTMLInputElement>(null);
  const checked = useRef('');

  async function check(raw: string) {
    const code = cleanCode(raw);
    if (!code) {
      checked.current = '';
      setBarcode({ state: 'idle' });
      return;
    }
    if (checked.current === code) return;
    checked.current = code;
    setBarcode({ state: 'checking', code });
    const result = await checkBarcode(code);
    if (checked.current === code) setBarcode(result);
  }

  /** "No barcode? Generate one": a free store EAN-13, already checked, then on to the name. */
  async function generate() {
    setGenerating(true);
    setError('');
    try {
      const code = await freeStoreBarcode();
      checked.current = code;
      setDraft((d) => ({ ...d, barcode: code }));
      setBarcode({ state: 'free', code });
      nameRef.current?.focus();
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setGenerating(false);
    }
  }

  // Typed (not scanned) codes are checked once the typing pauses.
  useEffect(() => {
    const code = cleanCode(draft.barcode);
    if (!code || checked.current === code) return;
    const timeout = setTimeout(() => void check(code), 500);
    return () => clearTimeout(timeout);
  }, [draft.barcode]);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const problem = blocked || draftProblem(draft, barcode);
    if (problem) {
      setError(problem);
      if (!draft.name.trim()) nameRef.current?.focus();
      return;
    }
    setSaving(true);
    setError('');
    try {
      const result = await saveQuickProduct(draft, can, key.current);
      setSaved(result);
      notify(
        result.warnings.length
          ? `${result.name} was added, but some steps need attention.`
          : `${result.name} was added successfully.`,
      );
      await Promise.all([
        refresh(),
        qc.invalidateQueries({ queryKey: ['items'] }),
        qc.invalidateQueries({ queryKey: ['pos'] }),
      ]);
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setSaving(false);
    }
  }

  function addAnother() {
    setDraft(nextDraft(draft, lists));
    setBarcode({ state: 'idle' });
    checked.current = '';
    setSaved(undefined);
    setError('');
    key.current = newRequestKey();
  }

  useEffect(() => {
    if (!saved) barcodeRef.current?.focus();
  }, [saved]);

  function openItem(id: string) {
    onClose();
    navigate(`/products?item=${encodeURIComponent(id)}`);
  }

  return (
    <Overlay
      title="Add product"
      subtitle="Scan the barcode, type the name and price, and it is ready to sell at the till."
      className="quick-product-dialog"
      onClose={() => {
        if (!saving) onClose();
      }}
    >
      {saved ? (
        <>
          <QuickProductSaved
            result={saved}
            can={can}
            onAddAnother={addAnother}
            onDone={onClose}
            onPrintLabel={saved.barcode ? () => setPrinting(true) : undefined}
          />
          {printing && saved.barcode && (
            <ProductLabelDialog
              items={[
                {
                  id: saved.id,
                  barcode: saved.barcode,
                  name: saved.name,
                  sku: saved.sku,
                  unit: draft.uom,
                  uom: draft.uom,
                  available: saved.stock?.status === 'POSTED' ? saved.stock.quantity : 0,
                  price: saved.price,
                },
              ]}
              onClose={() => setPrinting(false)}
            />
          )}
        </>
      ) : (
        <QuickProductForm
          draft={draft}
          lists={lists}
          can={can}
          barcode={barcode}
          saving={saving}
          error={error}
          blocked={blocked}
          barcodeRef={barcodeRef}
          nameRef={nameRef}
          generating={generating}
          onGenerate={() => void generate()}
          onChange={(patch) => setDraft((d) => ({ ...d, ...patch }))}
          onCheck={(code) => void check(code)}
          onOpenItem={openItem}
          onSubmit={submit}
          onCancel={onClose}
        />
      )}
    </Overlay>
  );
}

const unitLabel = (u: Row) => `${text(u.name)} (${text(u.code)})`;

/** The form body (no workspace or router hooks, so it renders on its own in tests). */
export function QuickProductForm({
  draft,
  lists,
  can,
  barcode,
  saving,
  error,
  blocked,
  barcodeRef,
  nameRef,
  generating = false,
  onGenerate,
  onChange,
  onCheck,
  onOpenItem,
  onSubmit,
  onCancel,
}: {
  draft: Draft;
  lists: QuickLists;
  can: QuickAbilities;
  barcode: BarcodeCheck;
  saving: boolean;
  error: string;
  blocked?: string;
  barcodeRef?: RefObject<HTMLInputElement | null>;
  nameRef?: RefObject<HTMLInputElement | null>;
  generating?: boolean;
  /** "No barcode? Generate one" (absent: no button). */
  onGenerate?: () => void;
  onChange: (patch: Partial<Draft>) => void;
  onCheck: (code: string) => void;
  onOpenItem: (id: string) => void;
  onSubmit: (event: FormEvent<HTMLFormElement>) => void;
  onCancel: () => void;
}) {
  // Scanners set to end a code with Tab or with nothing: the scan is checked and the name comes next, as with Enter.
  const scanKeys = useScanField((value) => {
    onCheck(value);
    nameRef?.current?.focus();
  });
  const stocked = isStockedType(draft.type);
  const taken = barcode.state === 'taken' && barcode.code === cleanCode(draft.barcode);
  const units = lists.units.filter((u) => u.active !== false || u.code === draft.uom);
  const categories = lists.categories.filter((c) => c.active !== false || c.id === draft.categoryId);
  const field = (
    label: string,
    control: ReactNode,
    opts: { hint?: string; optional?: boolean; wide?: boolean } = {},
  ) => (
    <label className={`qp-field${opts.wide ? ' wide' : ''}`}>
      <span>
        {label}
        {opts.optional && <small>Optional</small>}
      </span>
      {control}
      {opts.hint && <em>{opts.hint}</em>}
    </label>
  );
  return (
    <form className="qp-form" onSubmit={onSubmit} noValidate>
      <div className="qp-fields">
        <label className="qp-field wide qp-barcode">
          <span>
            Scan or type barcode
            <small>Optional</small>
          </span>
          <span className="qp-barcode-input">
            <ScanBarcode size={24} aria-hidden="true" />
            <input
              ref={barcodeRef}
              name="barcode"
              autoFocus
              autoComplete="off"
              inputMode="text"
              enterKeyHint="next"
              maxLength={64}
              placeholder="Scan with the barcode scanner, or type the number"
              aria-invalid={taken || undefined}
              aria-describedby="qp-barcode-status"
              value={draft.barcode}
              onChange={(e) => onChange({ barcode: e.target.value })}
              onKeyDown={(e) => {
                scanKeys(e);
                barcodeKeyDown(e, () => nameRef?.current?.focus(), onCheck);
              }}
              onBlur={(e) => onCheck(e.target.value)}
            />
            {onGenerate && (
              <button
                type="button"
                className="button secondary qp-generate"
                disabled={generating || saving}
                onClick={onGenerate}
              >
                {generating ? (
                  <LoaderCircle className="spin" size={16} aria-hidden="true" />
                ) : (
                  <Sparkles size={16} aria-hidden="true" />
                )}
                No barcode? Generate one
              </button>
            )}
          </span>
          <BarcodeStatus barcode={barcode} current={cleanCode(draft.barcode)} onOpenItem={onOpenItem} />
        </label>
        {field(
          'Product name',
          <input
            ref={nameRef}
            name="name"
            required
            maxLength={160}
            autoComplete="off"
            placeholder="For example: Chocolate cake slice"
            value={draft.name}
            onChange={(e) => onChange({ name: e.target.value })}
          />,
          { wide: true },
        )}
        {can.price &&
          field(
            'Selling price (Rs.)',
            <input
              name="price"
              type="number"
              inputMode="decimal"
              min="0"
              step="0.01"
              placeholder="0.00"
              value={draft.price}
              onChange={(e) => onChange({ price: e.target.value })}
            />,
            { hint: 'The till sells it at this price.' },
          )}
        {field(
          'Unit',
          <select name="uom" value={draft.uom} onChange={(e) => onChange({ uom: e.target.value })}>
            {units.map((u) => (
              <option key={text(u.code)} value={text(u.code)}>
                {unitLabel(u)}
              </option>
            ))}
            {!units.some((u) => u.code === draft.uom) && <option value={draft.uom}>{draft.uom}</option>}
          </select>,
        )}
        {field(
          'Category',
          <select
            name="categoryId"
            value={draft.categoryId}
            onChange={(e) => onChange({ categoryId: e.target.value })}
          >
            <option value="">No category</option>
            {categories.map((c) => (
              <option key={text(c.id)} value={text(c.id)}>
                {text(c.path) || text(c.name)}
              </option>
            ))}
          </select>,
          { optional: true, hint: 'The till groups products by category.' },
        )}
        {stocked &&
          can.stock &&
          field(
            'Opening stock',
            <input
              name="openingQty"
              type="number"
              inputMode="decimal"
              min="0"
              step="any"
              placeholder="How many you have now"
              value={draft.openingQty}
              onChange={(e) => onChange({ openingQty: e.target.value })}
            />,
            { optional: true },
          )}
        {stocked &&
          can.stock &&
          lists.warehouses.length > 1 &&
          field(
            'Stock kept at',
            <select
              name="warehouseId"
              value={draft.warehouseId}
              onChange={(e) => onChange({ warehouseId: e.target.value })}
            >
              {lists.warehouses.map((w) => (
                <option key={text(w.id)} value={text(w.id)}>
                  {text(w.name)}
                </option>
              ))}
            </select>,
          )}
        <div className="qp-field wide">
          <span>
            Product photo
            <small>Optional</small>
          </span>
          <ImagePicker
            src={draft.image}
            alt="Product photo"
            disabled={saving}
            onPick={(image) => onChange({ image })}
            onRemove={() => onChange({ image: '' })}
          />
        </div>
        <details className="qp-more wide">
          <summary>More options</summary>
          <div className="qp-fields">
            {field(
              'Item type',
              <select name="type" value={draft.type} onChange={(e) => onChange({ type: e.target.value })}>
                {SHOP_TYPES.map((t) => (
                  <option key={t} value={t}>
                    {itemTypeLabels[t]}: {itemTypeHints[t]}
                  </option>
                ))}
              </select>,
            )}
            {field(
              'SKU (product code)',
              <input
                name="sku"
                maxLength={50}
                autoComplete="off"
                placeholder="Made from the name if empty"
                value={draft.sku}
                onChange={(e) => onChange({ sku: e.target.value })}
              />,
              { optional: true },
            )}
            {field(
              'Cost price (Rs.)',
              <input
                name="standardCost"
                type="number"
                inputMode="decimal"
                min="0"
                step="0.01"
                placeholder="0.00"
                value={draft.standardCost}
                onChange={(e) => onChange({ standardCost: e.target.value })}
              />,
              { optional: true },
            )}
            {can.price &&
              field(
                'Tax code',
                <select
                  name="taxCodeId"
                  value={draft.taxCodeId}
                  onChange={(e) => onChange({ taxCodeId: e.target.value })}
                >
                  <option value="">Workspace default</option>
                  {lists.taxCodes
                    .filter((t) => t.active !== false)
                    .map((t) => (
                      <option key={text(t.id)} value={text(t.id)}>
                        {text(t.code)} · {text(t.name)}
                      </option>
                    ))}
                </select>,
              )}
            {stocked &&
              field(
                'Reorder level',
                <input
                  name="reorderLevel"
                  type="number"
                  inputMode="decimal"
                  min="0"
                  step="any"
                  placeholder="0"
                  value={draft.reorderLevel}
                  onChange={(e) => onChange({ reorderLevel: e.target.value })}
                />,
                { optional: true, hint: 'Warn me when stock falls to this level.' },
              )}
            {field(
              'Storage',
              <select
                name="storageCondition"
                value={draft.storageCondition}
                onChange={(e) => onChange({ storageCondition: e.target.value })}
              >
                {storageConditions.map((c) => (
                  <option key={c} value={c}>
                    {storageLabels[c]}
                  </option>
                ))}
              </select>,
            )}
            {field(
              'Brand',
              <input
                name="brand"
                maxLength={80}
                value={draft.brand}
                onChange={(e) => onChange({ brand: e.target.value })}
              />,
              { optional: true },
            )}
            {field(
              'Description',
              <textarea
                name="description"
                rows={2}
                maxLength={2000}
                value={draft.description}
                onChange={(e) => onChange({ description: e.target.value })}
              />,
              { optional: true, wide: true },
            )}
          </div>
        </details>
        {blocked && (
          <div role="note" className="readonly-note wide">
            {blocked}
          </div>
        )}
        {error && (
          <div role="alert" className="form-error wide">
            {error}
          </div>
        )}
      </div>
      <div className="dialog-footer qp-footer">
        <button type="button" className="button secondary" onClick={onCancel} disabled={saving}>
          Cancel
        </button>
        <button className="button primary" disabled={saving || !!blocked || taken} title={blocked}>
          {saving && <LoaderCircle className="spin" size={18} />}
          {saving ? 'Saving…' : 'Save product'}
        </button>
      </div>
    </form>
  );
}

function BarcodeStatus({
  barcode,
  current,
  onOpenItem,
}: {
  barcode: BarcodeCheck;
  current: string;
  onOpenItem: (id: string) => void;
}) {
  const stale = barcode.state === 'idle' || barcode.code !== current;
  return (
    <span
      id="qp-barcode-status"
      className={`qp-barcode-status ${stale ? '' : barcode.state}`}
      aria-live="polite"
    >
      {stale ? (
        'A scanner types the code and moves on to the name by itself.'
      ) : barcode.state === 'checking' ? (
        'Checking the barcode…'
      ) : barcode.state === 'free' ? (
        'New barcode: ready to use.'
      ) : barcode.state === 'taken' ? (
        <>
          <TriangleAlert size={16} aria-hidden="true" /> This barcode is already used by{' '}
          <a
            href={`/products?item=${encodeURIComponent(barcode.itemId)}`}
            onClick={(e) => {
              e.preventDefault();
              onOpenItem(barcode.itemId);
            }}
          >
            {barcode.name}
          </a>{' '}
          ({barcode.sku}). Open it instead of adding it again.
        </>
      ) : barcode.state === 'error' ? (
        `Could not check the barcode: ${barcode.message}`
      ) : null}
    </span>
  );
}

export function QuickProductSaved({
  result,
  can,
  onAddAnother,
  onDone,
  onPrintLabel,
}: {
  result: SaveResult;
  can: QuickAbilities;
  onAddAnother: () => void;
  onDone: () => void;
  /** Print the new product's barcode label (absent: it has no barcode). */
  onPrintLabel?: () => void;
}) {
  return (
    <div className="qp-saved">
      <div className="qp-saved-body" role="status">
        <CircleCheck size={40} aria-hidden="true" />
        <div>
          <h3>
            {result.name} added ({result.sku})
          </h3>
          {savedSummary(result, can).map((line) => (
            <p key={line}>{line}</p>
          ))}
          {result.warnings.map((line) => (
            <p key={line} className="qp-warning">
              {line}
            </p>
          ))}
        </div>
      </div>
      <div className="dialog-footer qp-footer">
        <button type="button" className="button secondary" onClick={onDone}>
          Done
        </button>
        {onPrintLabel && (
          <button type="button" className="button secondary" onClick={onPrintLabel}>
            <Printer size={16} aria-hidden="true" /> Print label
          </button>
        )}
        <button type="button" className="button primary" autoFocus onClick={onAddAnother}>
          Add another
        </button>
      </div>
    </div>
  );
}
