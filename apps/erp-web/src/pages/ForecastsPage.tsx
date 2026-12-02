import { useState } from 'react';
import { useUrlParams } from '../app/urlState';
import { useWorkspace } from '../app/workspace';
import { Empty, Panel } from '../components';
import { ForecastEvidence } from '../features/forecasting/ForecastEvidence';
import { useDemandForecast, useForecastItems } from '../features/forecasting/api';
import { FORECAST_HORIZONS, readForecastFilters } from '../features/forecasting/url';
import { LoadMore, QueryState } from '../features/inventory/shared';
import { useDebounced } from '../features/quality/shared';
import { today } from '../lib/format';
import '../features/forecasting/forecasting.css';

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
  const [params, update] = useUrlParams();
  const maxDate = today();
  const { itemId, asOf, horizonWeeks } = readForecastFilters(params, maxDate);
  const catalog = useForecastItems(userId, useDebounced(search.trim()));
  const products = catalog.data?.pages.flatMap((page) => page.items) ?? [];
  const result = useDemandForecast(userId, itemId, asOf, horizonWeeks, !!itemId && !!asOf);
  const selected = products.find((item) => item.id === itemId) ?? result.data?.item;
  const options =
    selected && !products.some((item) => item.id === selected.id) ? [selected, ...products] : products;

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
              value={itemId}
              onChange={(event) =>
                update({
                  item: event.target.value,
                  asOf: asOf || params.get('asOf'),
                  horizonWeeks: String(horizonWeeks),
                })
              }
              disabled={catalog.isPending && !itemId}
            >
              <option value="">{catalog.isPending ? 'Loading items…' : 'Choose an item'}</option>
              {itemId && !selected && (
                <option value={itemId}>
                  {asOf && result.isPending ? 'Loading selected item…' : 'Selected item'}
                </option>
              )}
              {options.map((item) => (
                <option key={item.id} value={item.id}>
                  {item.sku} · {item.name}
                </option>
              ))}
            </select>
          </label>
          <label>
            As-of date
            <input
              type="date"
              value={asOf}
              max={maxDate}
              onChange={(event) => update({ asOf: event.target.value || maxDate })}
            />
          </label>
          <label>
            Horizon
            <select value={horizonWeeks} onChange={(event) => update({ horizonWeeks: event.target.value })}>
              {FORECAST_HORIZONS.map((weeks) => (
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
      {!asOf ? (
        <Panel>
          <Empty title="Choose a valid as-of date" body="Use today's date or an earlier date." />
        </Panel>
      ) : !itemId ? (
        <Panel>
          <Empty title="Choose a finished item" body="Review its posted shipments and forecast evidence." />
        </Panel>
      ) : (
        <QueryState pending={result.isPending} error={result.error} retry={() => void result.refetch()}>
          {result.data && <ForecastEvidence result={result.data} />}
        </QueryState>
      )}
    </div>
  );
}
