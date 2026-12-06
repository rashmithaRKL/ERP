import { CartesianGrid, Line, LineChart, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts';
import { Empty, Panel, Table } from '../../components';
import { fmt, text } from '../../lib/format';
import type { Forecast, ForecastMethod, ForecastStatus } from './api';

const METHOD_LABELS: Record<ForecastMethod, string> = {
  LAST_WEEK: 'Last week',
  TRAILING_4_WEEK_MEAN: 'Four-week average',
};

const STATUS_MESSAGES: Record<Exclude<ForecastStatus, 'AVAILABLE'>, [string, string]> = {
  NO_HISTORY: [
    'No posted shipments yet',
    'A forecast requires at least 12 observed weeks, with shipments in at least four.',
  ],
  TOO_FEW_WEEKS: [
    'Shipment history is too short',
    'The forecast needs at least 12 completed weeks after shipment history begins.',
  ],
  SPARSE_HISTORY: [
    'Shipments are too sparse',
    'The forecast needs positive shipment quantities in at least four completed weeks.',
  ],
};

const dateLabel = new Intl.DateTimeFormat('en-LK', {
  day: 'numeric',
  month: 'short',
  year: 'numeric',
  timeZone: 'UTC',
});
const shortDateLabel = new Intl.DateTimeFormat('en-LK', { day: 'numeric', month: 'short', timeZone: 'UTC' });
const labelDay = (day: string) => dateLabel.format(new Date(`${day}T00:00:00Z`));
const labelTick = (day: string) => shortDateLabel.format(new Date(`${day}T00:00:00Z`));

export function ForecastEvidence({ result }: { result: Forecast }) {
  const { coverage, evaluation, forecast, history, item, method, status } = result;
  const visibleHistory = history.filter((week) => week.quantity !== null);
  const chart = [
    ...visibleHistory.map((week) => ({ week: week.weekStart, shipped: week.quantity, forecast: null })),
    ...forecast.map((week) => ({ week: week.weekStart, shipped: null, forecast: week.quantity })),
  ];
  const quantities = [
    ...forecast.map((week) => ({
      id: week.weekStart,
      week: week.weekStart,
      type: 'Forecast',
      quantity: week.quantity,
      rows: null,
    })),
    ...[...visibleHistory].reverse().map((week) => ({
      id: week.weekStart,
      week: week.weekStart,
      type: 'Posted shipments',
      quantity: week.quantity,
      rows: week.shipmentRows,
    })),
  ];
  const modelRows = evaluation?.candidates.map((candidate) => ({
    id: candidate.method,
    method: METHOD_LABELS[candidate.method],
    estimate: fmt(candidate.weeklyEstimate, 6),
    mae: fmt(candidate.mae, 6),
    wape: candidate.wapePercent === null ? 'Undefined (zero actual)' : `${fmt(candidate.wapePercent, 2)}%`,
  }));

  return (
    <>
      <Panel
        title={`${item.sku} · ${item.name}`}
        subtitle={`Completed ISO weeks before ${labelDay(coverage.cutoffExclusive)}`}
      >
        <dl className="forecast-coverage">
          <div>
            <dt>Observed weeks</dt>
            <dd>
              {coverage.observedWeeks} / {history.length}
            </dd>
          </div>
          <div>
            <dt>Weeks with shipments</dt>
            <dd>{coverage.positiveWeeks}</dd>
          </div>
          <div>
            <dt>Posted shipment allocations</dt>
            <dd>{fmt(coverage.shipmentRows)}</dd>
          </div>
        </dl>
        {status === 'AVAILABLE' && method ? (
          <p className="forecast-note">
            Selected baseline <strong>{METHOD_LABELS[method]}</strong> · {result.horizonWeeks} week forecast
          </p>
        ) : status !== 'AVAILABLE' ? (
          <Empty title={STATUS_MESSAGES[status][0]} body={STATUS_MESSAGES[status][1]} />
        ) : null}
      </Panel>

      {chart.length > 0 && (
        <Panel title="Weekly quantities" subtitle={`Base unit · ${item.unit}`}>
          <div className="forecast-chart" aria-hidden="true">
            <ResponsiveContainer width="100%" height="100%" minWidth={0}>
              <LineChart
                data={chart}
                margin={{ top: 4, right: 14, left: 8, bottom: 4 }}
                accessibilityLayer={false}
              >
                <CartesianGrid vertical={false} stroke="var(--border)" />
                <XAxis
                  dataKey="week"
                  tickFormatter={labelTick}
                  tick={{ fill: 'var(--text)', fontSize: 11 }}
                  minTickGap={26}
                />
                <YAxis
                  width={52}
                  tickFormatter={(n: number) => fmt(n, 2)}
                  tick={{ fill: 'var(--text)', fontSize: 11 }}
                />
                <Tooltip
                  labelFormatter={(day) => labelDay(String(day))}
                  formatter={(value) => `${fmt(value, 6)} ${item.unit}`}
                  contentStyle={{
                    background: 'var(--surface)',
                    borderColor: 'var(--border)',
                    color: 'var(--text)',
                  }}
                />
                <Line
                  type="linear"
                  dataKey="shipped"
                  name="Posted shipments"
                  stroke="var(--tone-blue)"
                  strokeWidth={2}
                  dot={{ r: 2 }}
                  isAnimationActive={false}
                />
                <Line
                  type="linear"
                  dataKey="forecast"
                  name="Forecast"
                  stroke="var(--tone-violet)"
                  strokeWidth={2}
                  strokeDasharray="5 4"
                  dot={{ r: 3 }}
                  isAnimationActive={false}
                />
              </LineChart>
            </ResponsiveContainer>
          </div>
          <p className="forecast-note forecast-legend">
            <span>Posted shipments</span>
            {forecast.length > 0 && <span>Forecast</span>}
          </p>
          <Table
            key={`${item.id}:${result.asOf}:${result.horizonWeeks}`}
            rows={quantities}
            columns={[
              { key: 'week', label: 'Week beginning', render: (row) => labelDay(text(row.week)) },
              { key: 'type', label: 'Series' },
              { key: 'quantity', label: `Quantity (${item.unit})`, render: (row) => fmt(row.quantity, 6) },
              { key: 'rows', label: 'Posted allocations' },
            ]}
            label="Historical and forecast weekly quantities"
          />
        </Panel>
      )}

      {evaluation && modelRows && (
        <Panel title="Backtest evidence">
          <p className="forecast-note">
            Each baseline was fitted to {evaluation.trainingWeeks} weeks from{' '}
            {labelDay(evaluation.trainingStart)}. Its estimate stayed fixed for the{' '}
            {evaluation.validationWeeks}-week holdout beginning {labelDay(evaluation.validationStart)}. The
            lowest mean absolute error selected the method, then that method was fitted again on all observed
            weeks.
          </p>
          <Table
            rows={modelRows}
            columns={[
              { key: 'method', label: 'Baseline' },
              { key: 'estimate', label: `Holdout estimate per week (${item.unit})` },
              { key: 'mae', label: `Mean absolute error (${item.unit})` },
              { key: 'wape', label: 'Weighted absolute percentage error' },
            ]}
            compact
            label="Baseline comparison on the holdout"
          />
        </Panel>
      )}

      <Panel title="Shipment source">
        <div className="forecast-note">
          <p>
            Quantities come from posted delivery allocations in the item’s base unit. Customer returns and
            credit notes leave those outbound quantities as recorded. Shipments can understate customer demand
            when stock is unavailable.
          </p>
          <p>
            Weeks begin Monday in {result.source.timeZone}. The window begins{' '}
            {labelDay(coverage.historyStart)}. The week containing the as-of date is excluded from training.
            {coverage.observedFrom && (
              <>
                {' '}
                Coverage starts {labelDay(coverage.observedFrom)}. Weeks from then with no postings count as
                zero.
              </>
            )}
          </p>
        </div>
      </Panel>
    </>
  );
}
