import { useDeferredValue, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Search } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { text } from '../../lib/format';
import { useTaxCodes } from '../tax/api';
import { PrinterButton } from './printer/PrinterButton';
import { printReceipt } from './printer/printing';
import { BankPaymentSettings } from './BankPaymentSettings';
import { ShopServersCard } from './ShopServerCard';
import { METHOD_TYPES, MANAGERS, POS, qs, usePosRefresh, useRegisters } from './api';
import type { Register, Registers } from './api';
import { noSaleNeedsApproval, registerControls, voidLimit } from './controls';
import { posMoney } from './money';
import { PosTable } from './PosHistory';
import { receiptPrinterTestHtml } from './receipt';
import { receiptLanguage, receiptLanguageNames, receiptLanguages } from './receiptText';
import { flag, Money, opt, PosDialog, str } from './shared';

type Methods = { items: Row[]; accounts: { code: string; name: string }[] };
type SetupAction =
  | { type: 'register' | 'method'; row?: Row }
  | { type: 'cashiers'; register: Register }
  | { type: 'end-price' | 'delete-key'; row: Row }
  | { type: 'price' | 'quick-key' | 'pin' };

const status = (row: Row) => (row.active ? 'Active' : 'Inactive');
const voidApprovalLabel = (row: Row) => {
  const limit = voidLimit(row);
  return limit ? `From ${posMoney(limit)}` : 'Never';
};
const noSaleLabel = (row: Row) => (noSaleNeedsApproval(row) ? 'Supervisor' : 'Cashier');

/** Registers & payment methods tab: registers with their cashiers, payment methods and the manager's PIN. */
export function PosRegisters() {
  const { can } = useWorkspace();
  const manage = can(...MANAGERS);
  const [action, setAction] = useState<SetupAction | null>(null);
  const registers = useRegisters();
  const methods = useQuery({
    queryKey: [POS, 'payment-methods'],
    queryFn: () => request<Methods>('/pos/payment-methods'),
  });
  return (
    <section className="pos-pane-body">
      {manage && (
        <div className="panel pos-config-card">
          <header className="panel-heading pos-config-head">
            <h3>Supervisor PIN</h3>
            <span className="pos-spacer" />
            <button className="button secondary" onClick={() => setAction({ type: 'pin' })}>
              Set supervisor PIN
            </button>
            <p>Managers approve discounts, price overrides, voids and cash outs with it.</p>
          </header>
        </div>
      )}
      <div className="panel pos-config-card">
        <header className="panel-heading pos-config-head">
          <h3>Registers</h3>
          <PrinterButton />
          <span className="pos-spacer" />
          {manage && registers.data && (
            <button className="button primary" onClick={() => setAction({ type: 'register' })}>
              New register
            </button>
          )}
        </header>
        {registers.isError && <p role="alert">{registers.error.message}</p>}
        {registers.isPending && <p role="status">Loading registers…</p>}
        {registers.data && (
          <PosTable
            rows={registers.data.items.map((row) => ({
              ...row,
              cashiers: row.cashiers.map((user) => text(user.name)).join(', '),
            }))}
            columns={[
              ['Register', 'name'],
              ['Warehouse', 'warehouse_name'],
              ['Session', 'open_session'],
              ['Cashiers', 'cashiers'],
              ['Void approval', 'void_approval_amount', (row) => voidApprovalLabel(row as Row)],
              ['No-sale', 'no_sale_requires_approval', (row) => noSaleLabel(row as Row)],
              ['Status', 'active', (row) => status(row as Row)],
              [
                'Actions',
                'id',
                (row) =>
                  manage && (
                    <>
                      <button
                        className="button secondary small"
                        onClick={() => setAction({ type: 'register', row: row as Row })}
                      >
                        Edit
                      </button>{' '}
                      <button
                        className="button secondary small"
                        onClick={() => {
                          const register = registers.data!.items.find((item) => item.id === row.id);
                          if (register) setAction({ type: 'cashiers', register });
                        }}
                      >
                        Assign cashiers
                      </button>{' '}
                      <button
                        className="button secondary small"
                        onClick={() =>
                          printReceipt(
                            receiptPrinterTestHtml(row.name, row.receipt_width, row.receipt_language),
                          )
                        }
                      >
                        Test receipt printer
                      </button>
                    </>
                  ),
              ],
            ]}
          />
        )}
      </div>
      <div className="panel pos-config-card">
        <header className="panel-heading pos-config-head">
          <h3>Payment methods</h3>
          <span className="pos-spacer" />
          {manage && methods.data && (
            <button className="button primary" onClick={() => setAction({ type: 'method' })}>
              New payment method
            </button>
          )}
        </header>
        {methods.isError && <p role="alert">{methods.error.message}</p>}
        {methods.data && (
          <PosTable
            rows={methods.data.items}
            columns={[
              ['Name', 'name'],
              ['Type', 'type', (row) => METHOD_TYPES[text(row.type)]],
              ['Account', 'account'],
              ['Status', 'active', (row) => status(row as Row)],
              [
                'Actions',
                'id',
                (row) =>
                  manage && (
                    <button
                      className="button secondary small"
                      onClick={() => setAction({ type: 'method', row: row as Row })}
                    >
                      Edit
                    </button>
                  ),
              ],
            ]}
          />
        )}
      </div>
      <BankPaymentSettings />
      <ShopServersCard />
      {action && manage && (
        <SetupDialog
          action={action}
          registers={registers.data}
          methods={methods.data}
          onClose={() => setAction(null)}
        />
      )}
    </section>
  );
}

function effective(row: Row) {
  const from = text(row.effective_from);
  const to = text(row.effective_to);
  const state = !row.active ? ' · ended' : row.current ? ' · current' : '';
  return (to ? `${from} – ${to}` : `from ${from}`) + state;
}

function priceLabel(row: Row) {
  if (row.open_price !== true) return <Money value={row.unit_price} />;
  return (
    <>
      Open <Money value={row.min_price} /> – <Money value={row.max_price} />
    </>
  );
}

/** Price book & quick keys tab. */
export function PosPriceBook() {
  const { can } = useWorkspace();
  const manage = can(...MANAGERS);
  const [action, setAction] = useState<SetupAction | null>(null);
  const [priceSearch, setPriceSearch] = useState('');
  const [cursors, setCursors] = useState(['']);
  const q = useDeferredValue(priceSearch.trim());
  const before = cursors[cursors.length - 1];
  const registers = useRegisters();
  const prices = useQuery({
    queryKey: [POS, 'prices', q, before],
    queryFn: ({ signal }) =>
      request<{ items: Row[]; next: string }>('/pos/prices' + qs({ q, before }), undefined, undefined, {
        signal,
      }),
  });
  const quickKeys = useQuery({
    queryKey: [POS, 'quick-keys'],
    queryFn: () => request<{ items: Row[] }>('/pos/quick-keys'),
  });
  return (
    <section className="pos-pane-body">
      <div className="panel pos-config-card">
        <header className="panel-heading pos-config-head">
          <h3>Price book</h3>
          <span className="pos-spacer" />
          {manage && registers.data && (
            <button className="button primary" onClick={() => setAction({ type: 'price' })}>
              New price
            </button>
          )}
          <p>
            Effective-dated prices per item unit or charge, for every register or one. Each entry carries the
            tax code the till applies; open prices take the amount the cashier enters between the minimum and
            maximum.
          </p>
        </header>
        <div className="pos-toolbar">
          <label className="pos-search-field">
            <Search size={16} aria-hidden="true" />
            <span className="sr-only">Search prices</span>
            <input
              className="pos-input"
              type="search"
              placeholder="Search prices"
              value={priceSearch}
              onChange={(event) => {
                setPriceSearch(event.target.value);
                setCursors(['']);
              }}
            />
          </label>
        </div>
        {prices.isError && <p role="alert">{prices.error.message}</p>}
        {prices.isPending && <p role="status">Loading prices…</p>}
        {prices.data && (
          <PosTable
            rows={prices.data.items}
            columns={[
              ['Item or charge', 'name'],
              ['Unit', 'unit'],
              ['Register', 'register_code', (row) => text(row.register_code) || 'All registers'],
              ['Tax code', 'tax_code', (row) => text(row.tax_code) || 'Default'],
              ['Effective', 'effective_from', (row) => effective(row as Row)],
              ['Price', 'unit_price', (row) => priceLabel(row as Row)],
              [
                'Actions',
                'id',
                (row) =>
                  manage &&
                  row.active && (
                    <button
                      className="button secondary small"
                      onClick={() => setAction({ type: 'end-price', row: row as Row })}
                    >
                      End price
                    </button>
                  ),
              ],
            ]}
          />
        )}
        <div className="pos-toolbar">
          {cursors.length > 1 && (
            <button className="button secondary" onClick={() => setCursors(cursors.slice(0, -1))}>
              Previous page
            </button>
          )}
          {prices.data?.next && (
            <button className="button secondary" onClick={() => setCursors([...cursors, prices.data!.next])}>
              Next page
            </button>
          )}
        </div>
      </div>
      <div className="panel pos-config-card">
        <header className="panel-heading pos-config-head">
          <h3>Quick keys</h3>
          <span className="pos-spacer" />
          {manage && registers.data && (
            <button className="button primary" onClick={() => setAction({ type: 'quick-key' })}>
              New quick key
            </button>
          )}
        </header>
        {quickKeys.isError && <p role="alert">{quickKeys.error.message}</p>}
        {quickKeys.data && (
          <PosTable
            rows={quickKeys.data.items}
            columns={[
              ['Label', 'label'],
              ['Category', 'category'],
              ['Position', 'position'],
              ['Register', 'register_code', (row) => text(row.register_code) || 'All registers'],
              [
                'Actions',
                'id',
                (row) =>
                  manage && (
                    <button
                      className="button secondary small"
                      onClick={() => setAction({ type: 'delete-key', row: row as Row })}
                    >
                      Remove key
                    </button>
                  ),
              ],
            ]}
          />
        )}
      </div>
      {action && manage && (
        <SetupDialog action={action} registers={registers.data} onClose={() => setAction(null)} />
      )}
    </section>
  );
}

function SetupDialog({
  action,
  registers,
  methods,
  onClose,
}: {
  action: SetupAction;
  registers?: Registers;
  methods?: Methods;
  onClose: () => void;
}) {
  const refresh = usePosRefresh();
  const taxCodes = useTaxCodes(action.type === 'price');
  const [priceKind, setPriceKind] = useState('ITEM');
  const [methodType, setMethodType] = useState(
    action.type === 'method' ? text(action.row?.type) || 'CARD' : 'CARD',
  );
  const finish = async (path: string, body: unknown, key: string) => {
    await request('/pos' + path, body, key);
    void refresh();
  };
  if (action.type === 'register' && registers) {
    const row = action.row;
    return (
      <PosDialog
        title={row ? 'Edit register' : 'New register'}
        submit="Save register"
        onClose={onClose}
        run={(form, key) =>
          finish(
            '/registers' + (row ? '/' + encodeURIComponent(row.id) : ''),
            {
              code: str(form, 'code'),
              name: str(form, 'name'),
              warehouseId: str(form, 'warehouseId'),
              receiptPrefix: str(form, 'prefix'),
              receiptWidth: str(form, 'width'),
              receiptLanguage: str(form, 'receiptLanguage'),
              headerText: opt(form, 'header'),
              footerText: opt(form, 'footer'),
              pricesIncludeTax: flag(form, 'taxIncluded'),
              maxDiscountPct: opt(form, 'discount'),
              secondPersonOverride: flag(form, 'second'),
              varianceThreshold: opt(form, 'variance'),
              cashOutLimit: opt(form, 'cashOut'),
              ...registerControls(form),
              active: flag(form, 'active'),
            },
            key,
          )
        }
      >
        <div className="pos-row">
          <label>
            Register code{' '}
            <input
              name="code"
              defaultValue={text(row?.code)}
              pattern="[A-Z0-9][A-Z0-9\-]{0,19}"
              readOnly={!!row}
              required
            />
          </label>
          <label>
            Name <input name="name" defaultValue={text(row?.name)} maxLength={80} required />
          </label>
          <label>
            Warehouse{' '}
            <select name="warehouseId" defaultValue={text(row?.warehouse_id)} required>
              <option value="" disabled>
                Select a warehouse
              </option>
              {registers.warehouses.map((warehouse) => (
                <option key={warehouse.id} value={warehouse.id}>
                  {text(warehouse.name)}
                </option>
              ))}
            </select>
          </label>
          <label>
            Receipt prefix{' '}
            <input
              name="prefix"
              defaultValue={text(row?.receipt_prefix)}
              pattern="[A-Z0-9]{1,8}"
              readOnly={!!row}
              required
            />
          </label>
          <label>
            Paper width{' '}
            <select name="width" defaultValue={text(row?.receipt_width) || '80'}>
              <option value="80">80 mm</option>
              <option value="58">58 mm</option>
            </select>
          </label>
          <label>
            Receipt language{' '}
            <select name="receiptLanguage" defaultValue={receiptLanguage(row?.receipt_language)}>
              {receiptLanguages.map((language) => (
                <option key={language} value={language}>
                  {receiptLanguageNames[language]}
                </option>
              ))}
            </select>
          </label>
          <label>
            Discount limit %{' '}
            <input
              name="discount"
              type="number"
              min="0"
              max="100"
              step="0.01"
              defaultValue={text(row?.max_discount_pct)}
            />
          </label>
          <label>
            Count review threshold{' '}
            <input
              name="variance"
              type="number"
              min="0"
              step="0.01"
              defaultValue={text(row?.variance_threshold)}
            />
          </label>
          <label>
            Cash out approval limit{' '}
            <input
              name="cashOut"
              type="number"
              min="0"
              step="0.01"
              defaultValue={text(row?.cash_out_limit)}
            />
          </label>
          <label>
            Void approval from amount{' '}
            <input
              name="voidApproval"
              type="number"
              min="0"
              step="0.01"
              placeholder="Never"
              aria-describedby="pos-void-approval-hint"
              defaultValue={text(row?.void_approval_amount)}
            />
            <small id="pos-void-approval-hint">
              Voids of this value or more need a supervisor. Empty = never.
            </small>
          </label>
        </div>
        <label>
          Receipt header <textarea name="header" maxLength={400} defaultValue={text(row?.header_text)} />
        </label>
        <label>
          Receipt footer <textarea name="footer" maxLength={400} defaultValue={text(row?.footer_text)} />
        </label>
        <label className="pos-check">
          <input type="checkbox" name="taxIncluded" defaultChecked={row?.prices_include_tax === true} />{' '}
          Prices include tax
        </label>
        <label className="pos-check">
          <input type="checkbox" name="second" defaultChecked={row?.second_person_override === true} />{' '}
          Require a second person for approvals
        </label>
        <label className="pos-check">
          <input
            type="checkbox"
            name="noSaleApproval"
            defaultChecked={row?.no_sale_requires_approval !== false}
          />{' '}
          No-sale needs a supervisor
        </label>
        <label className="pos-check">
          <input type="checkbox" name="active" defaultChecked={row?.active !== false} /> Active
        </label>
      </PosDialog>
    );
  }
  if (action.type === 'cashiers' && registers)
    return (
      <PosDialog
        title={`Assign cashiers · ${text(action.register.name)}`}
        submit="Save assignments"
        onClose={onClose}
        run={(form, key) =>
          finish(
            `/registers/${encodeURIComponent(action.register.id)}/cashiers`,
            { userIds: form.getAll('userIds') },
            key,
          )
        }
      >
        {registers.users.map((user) => (
          <label key={user.id} className="pos-check">
            <input
              type="checkbox"
              name="userIds"
              value={user.id}
              defaultChecked={action.register.cashiers.some((cashier) => cashier.id === user.id)}
            />{' '}
            {text(user.name)} ({text(user.role)})
          </label>
        ))}
      </PosDialog>
    );
  if (action.type === 'pin')
    return (
      <PosDialog
        title="Set your supervisor PIN"
        submit="Save PIN"
        onClose={onClose}
        run={(form, key) => finish('/pin', { pin: str(form, 'pin') }, key)}
      >
        <label>
          PIN{' '}
          <input
            name="pin"
            type="password"
            inputMode="numeric"
            autoComplete="new-password"
            pattern="[0-9]{6,12}"
            required
          />
        </label>
      </PosDialog>
    );
  if (action.type === 'method' && methods) {
    const row = action.row;
    return (
      <PosDialog
        title={row ? 'Edit payment method' : 'New payment method'}
        submit="Save method"
        onClose={onClose}
        run={(form, key) =>
          finish(
            '/payment-methods' + (row ? '/' + encodeURIComponent(row.id) : ''),
            {
              code: str(form, 'code'),
              name: str(form, 'name'),
              type: methodType,
              account: opt(form, 'account'),
              referenceRequired: flag(form, 'reference'),
              active: flag(form, 'active'),
              sortOrder: opt(form, 'sortOrder'),
            },
            key,
          )
        }
      >
        <label>
          Code{' '}
          <input
            name="code"
            pattern="[A-Z][A-Z0-9_]{1,19}"
            defaultValue={text(row?.code)}
            readOnly={!!row}
            required
          />
        </label>
        <label>
          Name <input name="name" maxLength={60} defaultValue={text(row?.name)} required />
        </label>
        <label>
          Type{' '}
          <select value={methodType} disabled={!!row} onChange={(event) => setMethodType(event.target.value)}>
            {Object.entries(METHOD_TYPES).map(([code, label]) => (
              <option key={code} value={code}>
                {label}
              </option>
            ))}
          </select>
        </label>
        {(methodType === 'CARD' || methodType === 'BANK') && (
          <label>
            Clearing account{' '}
            <select name="account" defaultValue={text(row?.account)} required>
              <option value="" disabled>
                Select an account
              </option>
              {methods.accounts.map((account) => (
                <option key={account.code} value={account.code}>
                  {account.code} · {account.name}
                </option>
              ))}
            </select>
          </label>
        )}
        <label>
          Sort order{' '}
          <input name="sortOrder" type="number" min="0" max="999" defaultValue={text(row?.sort_order)} />
        </label>
        <label className="pos-check">
          <input name="reference" type="checkbox" defaultChecked={row?.reference_required === true} /> Require
          payment reference
        </label>
        <label className="pos-check">
          <input name="active" type="checkbox" defaultChecked={row?.active !== false} /> Active
        </label>
      </PosDialog>
    );
  }
  if ((action.type === 'price' || action.type === 'quick-key') && registers) {
    const price = action.type === 'price';
    return (
      <PosDialog
        title={price ? 'New price' : 'New quick key'}
        submit={price ? 'Save price' : 'Save key'}
        onClose={onClose}
        run={(form, key) => {
          const target = {
            itemId: opt(form, 'itemId'),
            unit: opt(form, 'unit'),
            chargeCode: opt(form, 'chargeCode'),
            registerId: opt(form, 'registerId'),
          };
          if (priceKind === 'ITEM' && !target.itemId)
            throw new Error('Select a stock item from the search results.');
          return price
            ? finish(
                '/prices',
                {
                  ...target,
                  kind: priceKind,
                  name: opt(form, 'name'),
                  incomeAccount: opt(form, 'incomeAccount'),
                  price: str(form, 'price'),
                  openPrice: flag(form, 'openPrice'),
                  minPrice: opt(form, 'minPrice'),
                  maxPrice: opt(form, 'maxPrice'),
                  taxCodeId: opt(form, 'taxCodeId'),
                  effectiveFrom: str(form, 'effectiveFrom'),
                  effectiveTo: opt(form, 'effectiveTo'),
                },
                key,
              )
            : finish(
                '/quick-keys',
                {
                  ...target,
                  label: str(form, 'label'),
                  category: str(form, 'category'),
                  position: str(form, 'position'),
                },
                key,
              );
        }}
      >
        <label>
          Register{' '}
          <select name="registerId">
            <option value="">All registers</option>
            {registers.items.map((row) => (
              <option value={row.id} key={row.id}>
                {text(row.name)}
              </option>
            ))}
          </select>
        </label>
        <label>
          Applies to{' '}
          <select value={priceKind} onChange={(event) => setPriceKind(event.target.value)}>
            <option value="ITEM">Stock item</option>
            <option value="CHARGE">Charge</option>
          </select>
        </label>
        {priceKind === 'ITEM' ? (
          <ItemFields />
        ) : (
          <>
            <label>
              Charge code <input name="chargeCode" maxLength={20} pattern="[A-Z][A-Z0-9_]{1,19}" required />
            </label>
            {price && (
              <>
                <label>
                  Charge name <input name="name" maxLength={80} required />
                </label>
                <label>
                  Income account code <input name="incomeAccount" placeholder="SALES_REVENUE" required />
                </label>
              </>
            )}
          </>
        )}
        {price ? (
          <>
            <label>
              Price <input name="price" type="number" step="0.01" min="0" required />
            </label>
            <label>
              Tax code{' '}
              <select name="taxCodeId" defaultValue="">
                <option value="">
                  {priceKind === 'ITEM' ? 'Default: the item, then the workspace' : 'Default: the workspace'}
                </option>
                {(taxCodes.data?.items ?? [])
                  .filter((code) => code.active !== false)
                  .map((code) => (
                    <option key={code.id} value={code.id}>
                      {text(code.code)} · {text(code.name)}
                    </option>
                  ))}
              </select>
            </label>
            {taxCodes.isError && <p role="alert">{taxCodes.error.message}</p>}
            <label className="pos-check">
              <input type="checkbox" name="openPrice" /> Cashier enters price
            </label>
            <div className="pos-row">
              <label>
                Minimum price <input name="minPrice" type="number" step="0.01" min="0" />
              </label>
              <label>
                Maximum price <input name="maxPrice" type="number" step="0.01" min="0" />
              </label>
              <label>
                Effective from <input name="effectiveFrom" type="date" required />
              </label>
              <label>
                Effective to <input name="effectiveTo" type="date" />
              </label>
            </div>
          </>
        ) : (
          <>
            <label>
              Label <input name="label" maxLength={40} required />
            </label>
            <label>
              Category <input name="category" maxLength={40} required />
            </label>
            <label>
              Position <input name="position" type="number" min="1" max="99" required />
            </label>
          </>
        )}
      </PosDialog>
    );
  }
  if (action.type === 'end-price')
    return (
      <PosDialog
        title="End price"
        submit="End price"
        onClose={onClose}
        run={(form, key) =>
          finish(
            `/prices/${encodeURIComponent(action.row.id)}/end`,
            { effectiveTo: opt(form, 'effectiveTo') },
            key,
          )
        }
      >
        <label>
          Last day this price applies <input name="effectiveTo" type="date" />
        </label>
        <p>Leave the date blank to deactivate it now.</p>
      </PosDialog>
    );
  if (action.type === 'delete-key')
    return (
      <PosDialog
        title="Remove quick key"
        submit="Remove key"
        onClose={onClose}
        run={(_form, key) => finish(`/quick-keys/${encodeURIComponent(action.row.id)}/delete`, {}, key)}
      >
        <p>Remove {text(action.row.label)} from the till?</p>
      </PosDialog>
    );
  return null;
}

function ItemFields() {
  const [search, setSearch] = useState('');
  const [selected, setSelected] = useState<Row | null>(null);
  const query = useDeferredValue(search.trim());
  const result = useQuery({
    queryKey: [POS, 'item-lookup', query],
    queryFn: ({ signal }) =>
      request<{ items: Row[] }>('/lookups/items' + qs({ q: query }), undefined, undefined, { signal }),
    enabled: query.length > 0 && !selected,
  });
  return (
    <>
      <label>
        Find stock item{' '}
        <input
          value={search}
          onChange={(event) => {
            setSearch(event.target.value);
            setSelected(null);
          }}
        />
      </label>
      {result.isError && <p role="alert">{result.error.message}</p>}
      {!selected && result.data && (
        <div className="pos-results">
          {result.data.items.map((row) => (
            <button
              type="button"
              className="pos-result"
              key={row.id}
              onClick={() => {
                setSelected(row);
                setSearch(text(row.name));
              }}
            >
              {text(row.sku)} · {text(row.name)}
            </button>
          ))}
        </div>
      )}
      <input type="hidden" name="itemId" value={selected?.id ?? ''} />
      <label>
        Sales unit{' '}
        <input
          name="unit"
          key={selected?.id ?? ''}
          defaultValue={text(selected?.uom)}
          maxLength={20}
          required
        />
      </label>
    </>
  );
}
