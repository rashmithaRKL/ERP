import type { Value } from '../../lib/api';
import './costing.css';
import { text } from '../../lib/format';
import { STATUS_LABEL, statusTone } from './api';
import { barWidths, direction, drivers, varianceText } from './variance';

/** Version status chip. */
export function StandardBadge({ status }: { status: unknown }) {
  return (
    <span className={`badge ${statusTone(status)}`}>
      <i />
      {STATUS_LABEL[text(status)] ?? text(status).toLowerCase()}
    </span>
  );
}

/** A variance amount with its direction (U unfavourable in red, F favourable in green). */
export function Variance({ value, strong }: { value: Value | undefined; strong?: boolean }) {
  const d = direction(value);
  const content = varianceText(value);
  return (
    <span className={`cst-variance ${d}`} title={d === 'none' ? undefined : d}>
      {strong ? <strong>{content}</strong> : content}
    </span>
  );
}

/**
 * Variance drivers as diverging bars (unfavourable to the right in red, favourable to the left in green), largest
 * first; `onSelect` makes each row a button (drill-down).
 */
export function DriverBars({
  byType,
  label,
  onSelect,
}: {
  byType: Record<string, Value> | undefined;
  label: string;
  onSelect?: (type: string) => void;
}) {
  const rows = drivers(byType);
  if (!rows.length) return <p className="cst-note">No variance: actual cost equals the standard.</p>;
  const widths = barWidths(rows.map((r) => r.amount));
  return (
    <ol className="cst-bars" aria-label={label}>
      {rows.map((r, i) => {
        const d = r.amount > 0 ? 'unfavourable' : 'favourable';
        const content = (
          <>
            <span className="label">
              {r.label}
              <small>{r.hint}</small>
            </span>
            <span className="cst-diverging" aria-hidden="true">
              <span>
                {d === 'favourable' && <i className="favourable" style={{ width: `${widths[i]}%` }} />}
              </span>
              <span>
                {d === 'unfavourable' && <i className="unfavourable" style={{ width: `${widths[i]}%` }} />}
              </span>
            </span>
            <span className="value">
              <Variance value={r.amount} />
            </span>
          </>
        );
        return (
          <li key={r.key}>
            {onSelect ? (
              <button type="button" onClick={() => onSelect(r.key)}>
                {content}
              </button>
            ) : (
              <div>{content}</div>
            )}
          </li>
        );
      })}
    </ol>
  );
}
