import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { Pencil, Plus, Trash2 } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Empty, Overlay } from '../../components';
import type { Row } from '../../lib/api';
import { fmt, money, num, text } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import { QueryState } from '../inventory/shared';
import { useBakeryCommand, useRecipes } from './api';
import type { Recipe } from './api';
import { bySection, qty } from './plan';

/**
 * The Recipes tab of `/bake-plan`: what goes into each product per batch (sub-recipes such as a sponge or buttercream
 * included), the batch the bakers round to, labour and overhead per batch and the shelf life. Planners edit; with the
 * Manufacturing module, products with an approved BOM and no recipe here are listed from their BOM.
 */
export function RecipesTab() {
  const { can } = useWorkspace();
  const recipes = useRecipes();
  const [editing, setEditing] = useState<Recipe | 'new' | null>(null);
  const [removing, setRemoving] = useState<Recipe | null>(null);
  const data = recipes.data;
  const planner = can('PLANNER');
  return (
    <QueryState pending={recipes.isPending} error={recipes.error} retry={() => void recipes.refetch()}>
      {data && (
        <div className="bake-recipes">
          <div className="bake-toolbar">
            <p className="bake-note">
              Quantities are per batch, in each ingredient’s own unit. Costs and margins follow on the Margins
              page.
            </p>
            <span className="bake-spacer" />
            {planner && (
              <button type="button" className="button primary" onClick={() => setEditing('new')}>
                <Plus size={15} />
                New recipe
              </button>
            )}
          </div>
          {data.recipes.length === 0 ? (
            <Empty
              title="No recipes yet"
              body="Add the recipe of each product you bake to plan it and see its margin."
            />
          ) : (
            bySection(
              data.recipes.map((r) => ({
                ...r,
                section: r.planned ? r.section : 'Sub-recipes and not planned',
              })),
            ).map((group) => (
              <section key={group.section} className="bake-section">
                <h3>{group.section}</h3>
                <div className="bake-cards">
                  {group.rows.map((r) => (
                    <article key={r.item_id} className="bake-card">
                      <header>
                        <div>
                          <strong>{r.name}</strong>
                          <small>
                            {r.sku} · batch of {qty(r.batch_quantity, r.uom)}
                            {r.round_to != null && ` · bake in ${qty(r.round_to, r.uom)}`}
                            {r.shelf_life_days != null && ` · sells ${fmt(r.shelf_life_days)} d`}
                            {r.source === 'BOM' && ' · from its BOM'}
                          </small>
                        </div>
                        {planner && r.source === 'RECIPE' && (
                          <span className="bake-card-actions">
                            <button
                              type="button"
                              className="icon-button"
                              aria-label={`Edit ${r.name}`}
                              onClick={() => setEditing(r)}
                            >
                              <Pencil size={14} />
                            </button>
                            <button
                              type="button"
                              className="icon-button"
                              aria-label={`Remove ${r.name}`}
                              onClick={() => setRemoving(r)}
                            >
                              <Trash2 size={14} />
                            </button>
                          </span>
                        )}
                      </header>
                      <ul>
                        {r.lines.map((l) => (
                          <li key={l.item_id}>
                            <span>
                              {l.name}
                              {l.sub_recipe && <small> · own recipe</small>}
                            </span>
                            <span>{qty(l.quantity, l.uom)}</span>
                          </li>
                        ))}
                      </ul>
                      {num(r.labour_per_batch) + num(r.overhead_per_batch) > 0 && (
                        <footer>
                          Labour {money(r.labour_per_batch)} · overhead {money(r.overhead_per_batch)} per
                          batch
                        </footer>
                      )}
                    </article>
                  ))}
                </div>
              </section>
            ))
          )}
          {editing && (
            <RecipeDialog
              recipe={editing === 'new' ? null : editing}
              products={data.products.filter(
                (p) =>
                  editing !== 'new' || !data.recipes.some((r) => r.item_id === p.id && r.source === 'RECIPE'),
              )}
              ingredients={data.ingredients}
              onClose={() => setEditing(null)}
            />
          )}
          {removing && <RemoveDialog recipe={removing} onClose={() => setRemoving(null)} />}
        </div>
      )}
    </QueryState>
  );
}

type LineDraft = { itemId: string; quantity: string };

function RecipeDialog({
  recipe,
  products,
  ingredients,
  onClose,
}: {
  recipe: Recipe | null;
  products: Row[];
  ingredients: Row[];
  onClose: () => void;
}) {
  const { run, busy } = useBakeryCommand();
  const key = useRef(newRequestKey());
  const [itemId, setItemId] = useState(recipe?.item_id ?? '');
  const [lines, setLines] = useState<LineDraft[]>(
    recipe
      ? recipe.lines.map((l) => ({ itemId: l.item_id, quantity: text(num(l.quantity)) }))
      : [{ itemId: '', quantity: '' }],
  );
  const [error, setError] = useState('');
  const uomOf = (id: string) =>
    text(ingredients.find((i) => i.id === id)?.uom ?? products.find((p) => p.id === id)?.uom);

  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const form = new FormData(e.currentTarget);
    const value = (name: string) => {
      const v = text(form.get(name)).trim();
      return v === '' ? null : v;
    };
    const filled = lines.filter((l) => l.itemId);
    if (!filled.length) return setError('Add at least one ingredient.');
    try {
      await run(
        '/bakery/recipes',
        {
          itemId,
          batchQuantity: value('batchQuantity'),
          roundTo: value('roundTo'),
          labourPerBatch: value('labourPerBatch') ?? '0',
          overheadPerBatch: value('overheadPerBatch') ?? '0',
          shelfLifeDays: value('shelfLifeDays'),
          section: value('section') ?? '',
          planned: form.get('planned') === 'on',
          notes: value('notes') ?? '',
          lines: filled.map((l) => ({ itemId: l.itemId, quantity: l.quantity })),
          version: recipe?.version ?? null,
        },
        'Recipe saved; costs and margins updated.',
        key.current,
      );
      onClose();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <Overlay
      title={recipe ? `Recipe: ${recipe.name}` : 'New recipe'}
      subtitle="One batch: what goes in and how many it makes. Sub-recipes (sponge, buttercream, dough) are products with their own recipe."
      onClose={() => !busy && onClose()}
      wide
    >
      <form onSubmit={submit}>
        <div className="bake-dialog bake-recipe-form">
          <label className="field bake-wide">
            <span>Product</span>
            <select value={itemId} required disabled={!!recipe} onChange={(e) => setItemId(e.target.value)}>
              <option value="">Choose a product…</option>
              {(recipe ? [{ id: recipe.item_id, sku: recipe.sku, name: recipe.name }] : products).map((p) => (
                <option key={p.id} value={p.id}>
                  {text(p.name)} · {text(p.sku)}
                </option>
              ))}
            </select>
          </label>
          <label className="field">
            <span>Makes per batch</span>
            <input
              name="batchQuantity"
              required
              inputMode="decimal"
              defaultValue={text(num(recipe?.batch_quantity) || '')}
            />
          </label>
          <label className="field">
            <span>Bake in multiples of</span>
            <input
              name="roundTo"
              inputMode="decimal"
              placeholder="a whole batch"
              defaultValue={recipe?.round_to != null ? text(num(recipe.round_to)) : ''}
            />
          </label>
          <label className="field">
            <span>Labour per batch (Rs.)</span>
            <input
              name="labourPerBatch"
              inputMode="decimal"
              defaultValue={text(num(recipe?.labour_per_batch))}
            />
          </label>
          <label className="field">
            <span>Overhead per batch (Rs.)</span>
            <input
              name="overheadPerBatch"
              inputMode="decimal"
              defaultValue={text(num(recipe?.overhead_per_batch))}
            />
          </label>
          <label className="field">
            <span>Sells for (days, the bake day included)</span>
            <input
              name="shelfLifeDays"
              inputMode="numeric"
              defaultValue={recipe?.shelf_life_days != null ? text(recipe.shelf_life_days) : ''}
            />
          </label>
          <label className="field">
            <span>Section on the baker’s sheet</span>
            <input
              name="section"
              maxLength={60}
              placeholder="Bread, Short eats, Cakes…"
              defaultValue={recipe?.section ?? ''}
            />
          </label>
          <label className="field bake-check">
            <input type="checkbox" name="planned" defaultChecked={recipe ? recipe.planned : true} />
            <span>On the daily bake plan (clear it for a sub-recipe)</span>
          </label>
          <fieldset className="bake-wide bake-lines">
            <legend>Ingredients per batch</legend>
            {lines.map((l, index) => (
              <div key={index} className="bake-line">
                <select
                  aria-label={`Ingredient ${index + 1}`}
                  value={l.itemId}
                  onChange={(e) =>
                    setLines(lines.map((x, i) => (i === index ? { ...x, itemId: e.target.value } : x)))
                  }
                >
                  <option value="">Choose an ingredient…</option>
                  {ingredients
                    .filter((i) => i.id !== itemId)
                    .map((i) => (
                      <option key={i.id} value={i.id}>
                        {text(i.name)} ({text(i.uom)})
                      </option>
                    ))}
                </select>
                <input
                  aria-label={`Quantity ${index + 1}`}
                  inputMode="decimal"
                  required={!!l.itemId}
                  value={l.quantity}
                  onChange={(e) =>
                    setLines(lines.map((x, i) => (i === index ? { ...x, quantity: e.target.value } : x)))
                  }
                />
                <span className="bake-unit">{uomOf(l.itemId)}</span>
                <button
                  type="button"
                  className="icon-button"
                  aria-label={`Remove ingredient ${index + 1}`}
                  onClick={() => setLines(lines.filter((_, i) => i !== index))}
                >
                  <Trash2 size={14} />
                </button>
              </div>
            ))}
            <button
              type="button"
              className="button secondary small"
              onClick={() => setLines([...lines, { itemId: '', quantity: '' }])}
            >
              <Plus size={13} />
              Add ingredient
            </button>
          </fieldset>
          <label className="field bake-wide">
            <span>Notes</span>
            <textarea name="notes" rows={2} maxLength={1000} defaultValue={recipe?.notes ?? ''} />
          </label>
          {error && (
            <div className="form-error bake-wide" role="alert">
              {error}
            </div>
          )}
        </div>
        <div className="dialog-footer">
          <button type="button" className="button secondary" disabled={busy} onClick={onClose}>
            Cancel
          </button>
          <button className="button primary" disabled={busy || !itemId}>
            Save recipe
          </button>
        </div>
      </form>
    </Overlay>
  );
}

function RemoveDialog({ recipe, onClose }: { recipe: Recipe; onClose: () => void }) {
  const { run, busy } = useBakeryCommand();
  const key = useRef(newRequestKey());
  const [error, setError] = useState('');
  async function submit(e: FormEvent) {
    e.preventDefault();
    try {
      await run(`/bakery/recipes/${recipe.item_id}/remove`, {}, 'Recipe removed.', key.current);
      onClose();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Overlay
      title={`Remove the recipe of ${recipe.name}?`}
      subtitle="It leaves the bake plan and the margins. Plans and bakes already recorded keep their figures."
      onClose={() => !busy && onClose()}
    >
      <form onSubmit={submit}>
        {error && (
          <div className="form-error" role="alert">
            {error}
          </div>
        )}
        <div className="dialog-footer">
          <button type="button" className="button secondary" disabled={busy} onClick={onClose}>
            Keep it
          </button>
          <button className="button primary danger" disabled={busy}>
            Remove recipe
          </button>
        </div>
      </form>
    </Overlay>
  );
}
