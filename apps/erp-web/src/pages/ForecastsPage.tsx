import { useState } from 'react';
import { useWorkspace } from '../app/workspace';
import { Empty, Panel } from '../components';
import { ForecastEvidence } from '../features/forecasting/ForecastEvidence';
import type { ForecastItem } from '../features/forecasting/api';
import { useDemandForecast, useForecastItems } from '../features/forecasting/api';
import { LoadMore, QueryState } from '../features/inventory/shared';
import { useDebounced } from '../features/quality/shared';
import { today } from '../lib/format';
import '../features/forecasting/forecasting.css';

const HORIZONS = Array.from({ length: 12 }, (_, i) => i + 1);

export default function ForecastsPage() {
  const { can, user } = useWorkspace();
  if (!user || !can('PLANNER')) {
    return (
      <Panel>
        <Empty
          title="Demand forecasts are restricted"
          body="Ask an administrator or planner to review the forecast."
        />
      </Panel>
    );
  }
  return <ForecastsView key={user.id} userId={user.id} />;
}

function ForecastsView({ userId }: { userId: string }) {
  const [search, setSearch] = useState('');
  const [selected, setSelected] = useState<ForecastItem>();
  const [asOf, setAsOf] = useState(today);
  const [horizon, setHorizon] = useState(4);
  const catalog = useForecastItems(userId, useDebounced(search.trim()));
  const products = catalog.data?.pages.flatMap((page) => page.items) ?? [];
  const options =
    selected && !products.some((item) => item.id === selected.id) ? [selected, ...products] : products;
  const maxDate = today();
  const validDate = !!asOf && asOf <= maxDate;
  const result = useDemandForecast(userId, selected?.id ?? '', asOf, horizon, !!selected && validDate);

  return (
    <div className="forecast-page">
      <Panel title="Forecast settings">
        <div className="forecast-fields">
          <label>
            Find a finished item
            <input
              type="search"
              value={search}
              onChange={(event) => setSearch(event.target.value)}
              placeholder="SKU or item name"
            />
          </label>
          <label>
            Finished item
            <select
              value={selected?.id ?? ''}
              onChange={(event) => setSelected(options.find((item) => item.id === event.target.value))}
              disabled={catalog.isPending && !selected}
            >
              <option value="">{catalog.isPending ? 'Loading items…' : 'Choose an item'}</option>
              {options.map((item) => (
                <option key={item.id} value={item.id}>
                  {item.sku} · {item.name}
                </option>
              ))}
            </select>
          </label>
          <label>
            As-of date
            <input type="date" value={asOf} max={maxDate} onChange={(event) => setAsOf(event.target.value)} />
          </label>
          <label>
            Horizon
            <select value={horizon} onChange={(event) => setHorizon(Number(event.target.value))}>
              {HORIZONS.map((weeks) => (
                <option key={weeks} value={weeks}>
                  {weeks} {weeks === 1 ? 'week' : 'weeks'}
                </option>
              ))}
            </select>
          </label>
        </div>
        {catalog.error ? (
          <QueryState pending={false} error={catalog.error} retry={() => void catalog.refetch()}>
            {null}
          </QueryState>
        ) : catalog.hasNextPage ? (
          <div className="forecast-picker-footer">
            <LoadMore query={catalog} count={products.length} />
          </div>
        ) : null}
        {catalog.isSuccess && products.length === 0 && (
          <p className="forecast-note" role="status">
            No finished items match this search.
          </p>
        )}
      </Panel>
      {!selected ? (
        <Panel>
          <Empty title="Choose a finished item" body="Review its posted shipments and forecast evidence." />
        </Panel>
      ) : !validDate ? (
        <Panel>
          <Empty title="Choose an as-of date" body="Use today's date or an earlier date." />
        </Panel>
      ) : (
        <QueryState pending={result.isPending} error={result.error} retry={() => void result.refetch()}>
          {result.data && <ForecastEvidence result={result.data} />}
        </QueryState>
      )}
    </div>
  );
}
