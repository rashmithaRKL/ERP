import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { AnimatePresence, motion, useIsPresent } from 'motion/react';
import { easeOut, useMotionPreferences } from '../../motion/motion';
import { Plus, Trash2, LoaderCircle, GitBranch } from 'lucide-react';
import { LookupPicker, Overlay } from '../../components';
import { request } from '../../lib/api';
import type { Row, State } from '../../lib/api';
import { text } from '../../lib/format';
import { QueryState } from '../inventory/shared';
import { useExplosion } from './api';

type MaterialLine = { key: string; itemId: string; quantity: string };
type BomDialogProps = {
  data: State;
  /** Edit this draft revision instead of creating a new one. */
  draft?: Row;
  onClose: () => void;
  onSuccess: () => void;
};

/**
 * BOM revision editor: creates a new draft revision, or (with `draft`) replaces a draft's output, yield and
 * components through `POST /api/boms/{id}` (V7). Approved revisions are immutable; copy them into a draft first.
 */
export default function BomDialog(props: BomDialogProps) {
  const { data, draft, onClose } = props;
  // A draft edit replaces its components, so it must load all of them when the snapshot was capped.
  const needsDetail = !!draft && !!data.truncated?.bomLines;
  const detail = useExplosion(draft?.id ?? '', needsDetail ? text(draft?.output_qty) : '');
  if (needsDetail && !detail.data) {
    return (
      <Overlay title={`Edit draft revision ${text(draft?.revision)}`} onClose={onClose} wide>
        <QueryState pending={detail.isPending} error={detail.error} retry={() => detail.refetch()}>
          {null}
        </QueryState>
      </Overlay>
    );
  }
  const components = needsDetail
    ? detail.data!.root.children.map((line) => ({ itemId: line.itemId, quantity: text(line.lineQty) }))
    : data.bomLines
        .filter((line) => line.bom_id === draft?.id)
        .map((line) => ({ itemId: text(line.item_id), quantity: text(line.quantity) }));
  return <BomForm {...props} components={components} />;
}

function BomForm({
  data,
  draft,
  onClose,
  onSuccess,
  components,
}: BomDialogProps & {
  components: Omit<MaterialLine, 'key'>[];
}) {
  const { reduced } = useMotionPreferences();
  const [productId, setProductId] = useState(text(draft?.product_id));
  const [lines, setLines] = useState<MaterialLine[]>(() =>
    components.length
      ? components.map((line) => ({ ...line, key: crypto.randomUUID() }))
      : [{ key: crypto.randomUUID(), itemId: '', quantity: '' }],
  );
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  const key = useRef(crypto.randomUUID());
  function update(index: number, field: 'itemId' | 'quantity', value: string) {
    setLines((prev) => prev.map((l, i) => (i === index ? { ...l, [field]: value } : l)));
  }
  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    setError('');
    setPending(true);
    const values = Object.fromEntries(new FormData(e.currentTarget));
    const components = lines.map(({ itemId, quantity }) => ({ itemId, quantity }));
    try {
      if (draft)
        await request(
          `/boms/${draft.id}`,
          { outputQty: values.outputQty, yieldFactor: values.yieldFactor, lines: components },
          key.current,
        );
      else await request('/boms', { ...values, lines: components }, key.current);
      onSuccess();
      onClose();
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setPending(false);
    }
  }
  return (
    <Overlay
      title={draft ? `Edit draft revision ${text(draft.revision)}` : 'Create a BOM revision'}
      subtitle={
        draft
          ? `${text(draft.product)} · replace the base output, yield and components before approval.`
          : 'Build a material formula, then approve it before use in production.'
      }
      onClose={() => {
        if (!pending) onClose();
      }}
      wide
    >
      <form onSubmit={submit}>
        <div className="form-fields">
          <label className="field">
            <span>Finished or semi-finished product</span>
            <LookupPicker
              kind="items"
              label="Finished or semi-finished product"
              noun="products"
              filter={{ type: ['FINISHED_GOOD', 'SEMI_FINISHED'], active: true }}
              known={data.items}
              required
              name="productId"
              value={productId}
              onChange={setProductId}
              disabled={!!draft}
              format={(item) =>
                `${text(item.name)} · ${text(item.sku)}${item.type === 'SEMI_FINISHED' ? ' · semi-finished' : ''}${item.active === false ? ' (inactive)' : ''}`
              }
            />
          </label>
          <label className="field">
            <span>Revision reference</span>
            <input
              name="revision"
              placeholder="e.g. R04"
              maxLength={30}
              required
              defaultValue={draft ? text(draft.revision) : undefined}
              disabled={!!draft}
            />
          </label>
          <label className="field">
            <span>Base output (pieces)</span>
            <input
              name="outputQty"
              type="number"
              min="1"
              step="1"
              defaultValue={draft ? text(Number(draft.output_qty)) : '1000'}
              required
            />
          </label>
          <label className="field">
            <span>Expected yield factor</span>
            <input
              name="yieldFactor"
              type="number"
              min="0.000001"
              max="1"
              step="0.000001"
              defaultValue={draft ? text(Number(draft.yield_factor)) : '1'}
              required
            />
            <em>Use 0.98 for a 98% expected yield.</em>
          </label>
        </div>
        <div className="bom-editor-lines">
          <h3>
            <GitBranch size={15} />
            Material components
          </h3>
          <AnimatePresence initial={false}>
            {lines.map((line, index) => (
              <MaterialRow
                key={line.key}
                line={line}
                index={index}
                items={data.items}
                productId={productId}
                reduced={reduced}
                removable={lines.length > 1}
                onUpdate={(field, value) => update(index, field, value)}
                onRemove={() => setLines(lines.filter((_, i) => i !== index))}
              />
            ))}
          </AnimatePresence>
          <button
            className="button secondary small"
            type="button"
            onClick={() => setLines([...lines, { key: crypto.randomUUID(), itemId: '', quantity: '' }])}
          >
            <Plus size={14} />
            Add material
          </button>
          <p className="settings-note">
            A semi-finished component expands through its own approved BOM (multi-level), so approve
            sub-assembly revisions first. Pieces are rounded upward at every level when an order is scaled.
            Approved revisions are immutable: copy one into a new draft to change it.
          </p>
          {error && (
            <div className="form-error" role="alert">
              {error}
            </div>
          )}
        </div>
        <div className="dialog-footer">
          <button type="button" className="button secondary" disabled={pending} onClick={onClose}>
            Cancel
          </button>
          <button className="button primary" disabled={pending}>
            {pending && <LoaderCircle className="spin" size={15} />}
            {draft ? 'Save draft changes' : 'Save draft revision'}
          </button>
        </div>
      </form>
    </Overlay>
  );
}

function MaterialRow({
  line,
  index,
  items,
  productId,
  reduced,
  removable,
  onUpdate,
  onRemove,
}: {
  line: MaterialLine;
  index: number;
  items: State['items'];
  productId: string;
  reduced: boolean;
  removable: boolean;
  onUpdate: (field: 'itemId' | 'quantity', value: string) => void;
  onRemove: () => void;
}) {
  const present = useIsPresent();
  return (
    <motion.div
      className="bom-editor-line"
      layout={reduced ? false : 'position'}
      inert={!present}
      style={{ overflow: 'hidden' }}
      initial={{ opacity: 0, height: reduced ? 'auto' : 0, marginBottom: 0 }}
      animate={{ opacity: 1, height: 'auto', marginBottom: 17 }}
      exit={{ opacity: 0, height: reduced ? 'auto' : 0, marginBottom: 0 }}
      transition={{ duration: reduced ? 0 : 0.2, ease: easeOut }}
    >
      <label className="field">
        <span>Material {index + 1}</span>
        <LookupPicker
          kind="items"
          label={`Material ${index + 1}`}
          noun="materials"
          filter={{ type: ['RAW_MATERIAL', 'PACKAGING', 'SEMI_FINISHED'], active: true }}
          known={items}
          exclude={(item) => item.id === productId}
          required
          disabled={!present}
          value={line.itemId}
          onChange={(id) => onUpdate('itemId', id)}
          format={(item) =>
            `${text(item.name)} · ${text(item.sku)} (${text(item.uom)})${item.type === 'SEMI_FINISHED' ? ' · semi-finished' : ''}${item.active === false ? ' (inactive)' : ''}`
          }
        />
      </label>
      <label className="field">
        <span>Quantity in base unit</span>
        <input
          disabled={!present}
          aria-label={`Component quantity ${index + 1}`}
          required
          type="number"
          min="0.000001"
          step="0.000001"
          value={line.quantity}
          onChange={(e) => onUpdate('quantity', e.target.value)}
        />
      </label>
      <button
        type="button"
        className="icon-button"
        aria-label={`Remove material ${index + 1}`}
        disabled={!present || !removable}
        onClick={onRemove}
      >
        <Trash2 size={16} />
      </button>
    </motion.div>
  );
}
