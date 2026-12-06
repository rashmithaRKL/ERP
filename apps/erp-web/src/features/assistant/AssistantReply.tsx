import { useState } from 'react';
import { ArrowUpRight, Check, ClipboardList, Download, Sparkles } from 'lucide-react';
import { Link } from 'react-router-dom';
import { useWorkspace } from '../../app/workspace';
import { csv, fmt, text } from '../../lib/format';

export type Answer = {
  summary: string;
  explanation: string | null;
  model: string | null;
  providerUnavailable: boolean;
  checkedAt: string | null;
  facts: { label: string; value: string }[];
  sources: { label: string; path: string; orderId: string | null }[];
  steps?: string[];
  action?: 'START_CYCLE_COUNT' | null;
  contextQuestion?: string;
};

export type CountInput = { warehouseId: string; warehouseName: string; blind: boolean };
type CountResult = { id: string; number: string; lines: number };

export type Turn = {
  id: string;
  question: string;
  page: string;
  contextQuestion?: string;
  answer?: Answer;
  error?: string;
  count?: { input: CountInput; saving?: boolean; error?: string; receipt?: CountResult };
};

export function AssistantReply({
  turn,
  canCount,
  saving,
  onCount,
  onClose,
}: {
  turn: Turn;
  canCount: boolean;
  saving: boolean;
  onCount: (input: CountInput) => void;
  onClose: () => void;
}) {
  const { openOrder } = useWorkspace();
  const answer = turn.answer;
  if (!answer) return null;
  return (
    <section className="assistant-answer" aria-label="Ask ERP answer">
      <span className="assistant-avatar">
        <Sparkles size={16} aria-hidden />
      </span>
      <div className="assistant-answer-body">
        <p>{answer.summary}</p>
        {!!answer.steps?.length && (
          <ol className="assistant-steps">
            {answer.steps.map((step) => (
              <li key={step}>{step}</li>
            ))}
          </ol>
        )}
        {answer.facts.length > 0 && (
          <dl className="assistant-facts">
            {answer.facts.map((fact) => (
              <div key={fact.label}>
                <dt>{fact.label}</dt>
                <dd>{fact.value}</dd>
              </div>
            ))}
          </dl>
        )}
        {answer.explanation && (
          <details className="assistant-explanation" open={!answer.steps?.length}>
            <summary>AI explanation</summary>
            <p>{answer.explanation}</p>
            {answer.model && <p className="assistant-mode">Model {answer.model}</p>}
          </details>
        )}
        {answer.providerUnavailable && (
          <p className="assistant-mode">AI models are busy. This answer uses ERP sources.</p>
        )}
        {answer.checkedAt && (
          <p className="assistant-mode">
            Checked{' '}
            {new Date(answer.checkedAt).toLocaleString(undefined, {
              dateStyle: 'medium',
              timeStyle: 'short',
              timeZone: 'Asia/Colombo',
            })}{' '}
            (Colombo time)
          </p>
        )}
        {answer.action === 'START_CYCLE_COUNT' && (canCount || turn.count?.receipt) && (
          <CountReview turn={turn} saving={saving} onCount={onCount} onClose={onClose} />
        )}
        <div className="assistant-sources">
          {answer.sources.map((source) => (
            <Link
              key={source.orderId ?? source.path}
              to={source.path}
              className="button secondary small"
              onClick={() => {
                onClose();
                if (source.orderId) openOrder(source.orderId);
              }}
            >
              {source.label}
              <ArrowUpRight size={14} aria-hidden />
            </Link>
          ))}
          {!!answer.facts.length && (
            <button
              className="button secondary small"
              type="button"
              onClick={() =>
                csv(
                  'erp-answer',
                  answer.facts.map(({ label, value }) => ({ id: label, field: label, value })),
                )
              }
            >
              <Download size={14} aria-hidden /> Export facts
            </button>
          )}
        </div>
      </div>
    </section>
  );
}

function CountReview({
  turn,
  saving,
  onCount,
  onClose,
}: {
  turn: Turn;
  saving: boolean;
  onCount: (input: CountInput) => void;
  onClose: () => void;
}) {
  const { data, user } = useWorkspace();
  const count = turn.count;
  const [warehouseId, setWarehouseId] = useState(count?.input.warehouseId ?? '');
  const [blind, setBlind] = useState(count?.input.blind ?? false);
  const warehouses = (data?.warehouses ?? []).filter((warehouse) => warehouse.active !== false);
  const warehouse = warehouses.find((item) => item.id === warehouseId);
  const reviewed = count?.input ?? (warehouse && { warehouseId, warehouseName: text(warehouse.name), blind });
  const readOnly = !!(user.entitlements?.readOnly || data?.licence?.readOnly);

  if (count?.receipt) {
    const { id, number, lines } = count.receipt;
    return (
      <div className="assistant-action">
        <strong>
          <Check size={17} aria-hidden /> Cycle count {number} started
        </strong>
        <p>
          {count.input.warehouseName} · {fmt(lines)} {lines === 1 ? 'lot' : 'lots'} ready to count
        </p>
        <Link
          className="button secondary small"
          to={`/inventory?tab=counts&count=${encodeURIComponent(id)}`}
          onClick={onClose}
        >
          Open count sheet
          <ArrowUpRight size={14} aria-hidden />
        </Link>
      </div>
    );
  }
  return (
    <form
      className="assistant-action"
      onSubmit={(event) => {
        event.preventDefault();
        if (reviewed && !readOnly && !saving) onCount(reviewed);
      }}
    >
      <strong>
        <ClipboardList size={17} aria-hidden /> Review cycle count
      </strong>
      <p>Starting the count records the current quantities for eligible lots in the selected warehouse.</p>
      {count ? (
        <p>
          {count.input.warehouseName} · {count.input.blind ? 'Blind count' : 'Standard count'}
        </p>
      ) : (
        <>
          <label className="assistant-field">
            Warehouse
            <select value={warehouseId} onChange={(event) => setWarehouseId(event.target.value)} required>
              <option value="">Choose a warehouse</option>
              {warehouses.map((item) => (
                <option key={item.id} value={item.id}>
                  {text(item.name)}
                </option>
              ))}
            </select>
          </label>
          <label className="assistant-checkbox">
            <input type="checkbox" checked={blind} onChange={(event) => setBlind(event.target.checked)} />
            Hide expected quantities from counters
          </label>
        </>
      )}
      {readOnly && <p role="status">This workspace is read-only.</p>}
      {data && !warehouses.length && !count && <p role="status">There are no active warehouses to count.</p>}
      {count?.error && <p role="alert">{count.error}</p>}
      <button
        className="button primary small"
        type="submit"
        disabled={!reviewed || saving || count?.saving || readOnly}
      >
        {count?.saving ? 'Starting count…' : count?.error ? 'Retry start' : 'Confirm and start count'}
      </button>
    </form>
  );
}
