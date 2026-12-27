import { useRef, useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { CheckCircle2, LoaderCircle, PackageMinus, Store, TriangleAlert } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Overlay, Panel } from '../../components';
import { request } from '../../lib/api';
import { ADMIN, dateTime, useInvalidateAdmin } from '../admin/api';
import { QueryState, Tone } from '../admin/shared';
import { BASE } from '../industry/industry';
import type { PackageCard, PackageList } from '../industry/industry';
import { PreviewDialog } from '../industry/IndustryPackagesTab';
import '../industry/industry.css';
import { cardLabel, changed, packSummary, START, toggleIn } from './startPack';
import type { SamplesRemoved, ShopPack, StartPackOverview } from './startPack';
import './startpack.css';

/**
 * Settings → Shop type (V133, ADMIN): choose a shop start pack (bakery and cake shop, grocery, pharmacy, phone and
 * electronics), preview what it adds and apply it once; switch the shop's pages and overview cards; remove the
 * sample products in one click. A new, empty workspace is sent here by the overview's first-run card.
 */
export function ShopTypeTab() {
  const { data, user, notify, refresh } = useWorkspace();
  const qc = useQueryClient();
  const invalidate = useInvalidateAdmin();
  const overview = useQuery({
    queryKey: [ADMIN, 'start-pack'],
    queryFn: () => request<StartPackOverview>(START),
  });
  const list = useQuery({
    queryKey: [ADMIN, 'industry-packages'],
    queryFn: () => request<PackageList>(BASE),
  });
  const [wizard, setWizard] = useState<PackageCard>();
  const [removing, setRemoving] = useState(false);
  const readOnly = !!data?.licence?.readOnly || !!user.publicDemo;
  const o = overview.data;
  const profile = o?.profile ?? null;
  const reload = async () => {
    await Promise.all([invalidate(), refresh(), qc.invalidateQueries({ queryKey: ['user'] })]);
  };

  return (
    <>
      <Panel
        title="Shop type"
        subtitle="Start a new shop in minutes: categories, sample products with Sri Lankan prices, a till with its receipt, reorder levels, expiry alerts and the pages and overview cards your kind of shop uses. Preview first: nothing changes until you apply, and your own records are never overwritten."
      >
        <QueryState pending={overview.isPending} error={overview.error} retry={() => void overview.refetch()}>
          {o && (
            <div className="spk-body">
              {profile ? (
                <div className="adm-note success" role="status">
                  <CheckCircle2 size={15} aria-hidden="true" />
                  <span>
                    Your shop is set up as <strong>{profile.name}</strong> (version {profile.version}, applied{' '}
                    {dateTime(profile.applied_at)}). You can still apply another pack&apos;s missing parts;
                    the shop type stays as it is.
                  </span>
                </div>
              ) : (
                <div className="adm-note" role="status">
                  <Store size={15} aria-hidden="true" />
                  <span>
                    <strong>Choose your shop type.</strong> Pick the pack closest to your shop and preview it.
                    The VAT codes are added only if you tick them (for a VAT-registered shop).
                  </span>
                </div>
              )}
              <ul className="ipk-cards spk-cards" aria-label="Shop types">
                {o.packs.map((pack) => (
                  <PackView
                    key={pack.code}
                    pack={pack}
                    current={profile?.package === pack.code}
                    readOnly={readOnly}
                    onPreview={() => setWizard(cardOf(pack, list.data))}
                  />
                ))}
              </ul>
            </div>
          )}
        </QueryState>
      </Panel>

      {o && profile && (
        <FeaturesPanel key={profile.updated_at} overview={o} readOnly={readOnly} onSaved={reload} />
      )}

      {o && (
        <Panel
          title="Sample products"
          subtitle="Products a start pack added to show how the shop works. Removing them deactivates them, ends their till prices and removes their quick keys; their history stays."
          action={
            o.samples.active > 0 && (
              <button
                type="button"
                className="button secondary small"
                disabled={readOnly}
                onClick={() => setRemoving(true)}
              >
                <PackageMinus size={14} />
                Remove sample products
              </button>
            )
          }
        >
          {o.samples.active === 0 ? (
            <div className="adm-state">No sample products are active.</div>
          ) : (
            <ul className="spk-samples" aria-label="Active sample products">
              {o.samples.items.map((s) => (
                <li key={s.id}>
                  <span>{s.name}</span>
                  <span className="adm-mono adm-muted">{s.sku}</span>
                </li>
              ))}
              {o.samples.active > o.samples.items.length && (
                <li className="adm-muted">and {o.samples.active - o.samples.items.length} more</li>
              )}
            </ul>
          )}
        </Panel>
      )}

      <AnimatePresence>
        {wizard && (
          <PreviewDialog
            key={wizard.code}
            card={wizard}
            version={wizard.version}
            sections={list.data?.sections ?? []}
            onClose={() => setWizard(undefined)}
            onApplied={() => {
              setWizard(undefined);
              void reload();
            }}
          />
        )}
        {removing && o && (
          <RemoveSamplesDialog
            key="remove"
            count={o.samples.active}
            onClose={() => setRemoving(false)}
            onRemoved={(result) => {
              setRemoving(false);
              notify(
                `${result.removed} sample ${result.removed === 1 ? 'product' : 'products'} removed: ${result.prices_ended} till prices ended, ${result.quick_keys_removed} quick keys removed.`,
              );
              void reload();
            }}
          />
        )}
      </AnimatePresence>
    </>
  );
}

/** The wizard's card: the package list's entry when loaded, else the start pack itself. */
function cardOf(pack: ShopPack, list: PackageList | undefined): PackageCard {
  const listed = list?.items.find((item) => item.code === pack.code);
  if (listed) return listed;
  return {
    ...pack,
    versions: [{ version: pack.version, sha256: pack.sha256, contents: pack.contents }],
    updateAvailable: false,
  };
}

function PackView({
  pack,
  current,
  readOnly,
  onPreview,
}: {
  pack: ShopPack;
  current: boolean;
  readOnly: boolean;
  onPreview: () => void;
}) {
  const shop = pack.shop;
  return (
    <li className={`ipk-card spk-card${current ? ' spk-current' : ''}`}>
      <div className="ipk-card-head">
        <Store size={18} aria-hidden="true" />
        <div>
          <h3>{pack.name}</h3>
          {shop?.tagline && <p className="ipk-description">{shop.tagline}</p>}
        </div>
      </div>
      <p className="ipk-description">{packSummary(pack.contents)}</p>
      {shop && (
        <dl className="spk-facts">
          <div>
            <dt>Team</dt>
            <dd>{shop.roles.map((r) => r.label).join(', ')}</dd>
          </div>
          {shop.receipt && (
            <div>
              <dt>Receipt</dt>
              <dd>
                {shop.receipt.header.split('\n')[0]}
                {shop.receipt.maxDiscountPct !== null &&
                  ` · cashier discounts up to ${shop.receipt.maxDiscountPct} %`}
              </dd>
            </div>
          )}
          <div>
            <dt>Overview</dt>
            <dd>{shop.overviewCards.map(cardLabel).join(', ')}</dd>
          </div>
        </dl>
      )}
      <div className="ipk-status">
        {current && <Tone tone="green">Your shop type</Tone>}
        {pack.lastApplied && !current && (
          <Tone tone="blue">Applied {dateTime(pack.lastApplied.applied_at)}</Tone>
        )}
      </div>
      <div className="ipk-card-actions">
        <button
          type="button"
          className={`button ${current || pack.lastApplied ? 'secondary' : 'primary'} small`}
          disabled={readOnly}
          onClick={onPreview}
        >
          Preview {current ? 'what is missing' : 'and apply'}
        </button>
      </div>
    </li>
  );
}

function FeaturesPanel({
  overview,
  readOnly,
  onSaved,
}: {
  overview: StartPackOverview;
  readOnly: boolean;
  onSaved: () => Promise<void>;
}) {
  const { notify } = useWorkspace();
  const all = overview.features.map((f) => f.code);
  const [features, setFeatures] = useState(() => overview.features.filter((f) => f.on).map((f) => f.code));
  const [cards, setCards] = useState(overview.chosenCards);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const key = useRef(crypto.randomUUID());
  const dirty = changed(overview.profile, features, cards);

  async function save() {
    setBusy(true);
    setError('');
    try {
      await request(`${START}/features`, { features, overviewCards: cards }, key.current);
      key.current = crypto.randomUUID();
      notify('Shop pages and overview cards saved.');
      await onSaved();
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <Panel
      title="Pages and overview cards"
      subtitle="Switch off the pages your shop does not use; they leave the navigation for everyone. Choose the cards the business overview shows."
    >
      <div className="spk-body">
        <fieldset className="ipk-fieldset">
          <legend>Shop pages</legend>
          <div className="ipk-sections">
            {overview.features.map((f) => (
              <label key={f.code} className="ipk-section">
                <input
                  type="checkbox"
                  checked={features.includes(f.code)}
                  disabled={readOnly}
                  onChange={() => {
                    setFeatures(toggleIn(features, f.code, all));
                    key.current = crypto.randomUUID();
                  }}
                />
                <span>
                  <strong>{f.label}</strong>
                  <span className="adm-muted">{f.description}</span>
                </span>
              </label>
            ))}
          </div>
        </fieldset>
        <fieldset className="ipk-fieldset">
          <legend>Overview cards</legend>
          <div className="ipk-sections">
            {overview.overviewCards.map((c) => (
              <label key={c} className="ipk-section">
                <input
                  type="checkbox"
                  checked={cards.includes(c)}
                  disabled={readOnly}
                  onChange={() => {
                    setCards(toggleIn(cards, c, overview.overviewCards));
                    key.current = crypto.randomUUID();
                  }}
                />
                <span>
                  <strong>{cardLabel(c)}</strong>
                </span>
              </label>
            ))}
          </div>
          {cards.length === 0 && (
            <p className="form-error" role="alert">
              Choose at least one card.
            </p>
          )}
        </fieldset>
        {error && (
          <div className="form-error" role="alert">
            {error}
          </div>
        )}
        <div className="spk-actions">
          <button
            type="button"
            className="button primary small"
            disabled={readOnly || busy || !dirty || cards.length === 0}
            onClick={() => void save()}
          >
            {busy && <LoaderCircle className="spin" size={14} />}
            Save pages and cards
          </button>
        </div>
      </div>
    </Panel>
  );
}

function RemoveSamplesDialog({
  count,
  onClose,
  onRemoved,
}: {
  count: number;
  onClose: () => void;
  onRemoved: (result: SamplesRemoved) => void;
}) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const key = useRef(crypto.randomUUID());
  async function remove() {
    setBusy(true);
    setError('');
    try {
      onRemoved(await request<SamplesRemoved>(`${START}/samples/remove`, {}, key.current));
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(false);
    }
  }
  return (
    <Overlay
      title="Remove sample products"
      onClose={() => {
        if (!busy) onClose();
      }}
    >
      <div className="adm-dialog-body">
        <div className="adm-note warning" role="alert">
          <TriangleAlert size={15} aria-hidden="true" />
          <span>
            {count} sample {count === 1 ? 'product' : 'products'} will be deactivated, their till prices ended
            and their quick keys removed. Stock, receipts and history stay; nothing is deleted. Applying the
            pack again does not bring them back.
          </span>
        </div>
        {error && (
          <div className="form-error" role="alert">
            {error}
          </div>
        )}
      </div>
      <div className="dialog-footer">
        <button type="button" className="button secondary" onClick={onClose} disabled={busy}>
          Cancel
        </button>
        <button type="button" className="button danger" disabled={busy} onClick={() => void remove()}>
          {busy && <LoaderCircle className="spin" size={16} />}
          Remove {count} sample {count === 1 ? 'product' : 'products'}
        </button>
      </div>
    </Overlay>
  );
}
