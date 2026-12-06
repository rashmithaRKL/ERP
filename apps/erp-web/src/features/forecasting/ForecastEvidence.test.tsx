import { renderToStaticMarkup } from 'react-dom/server';
import { expect, it } from 'vitest';
import { MotionProvider } from '../../motion/motion';
import type { Forecast } from './api';
import { ForecastEvidence } from './ForecastEvidence';

it('makes the full chart data reachable through the weekly quantities table', () => {
  const result: Forecast = {
    item: { id: 'bottle', sku: 'FG-001', name: 'Bottle', unit: 'each' },
    asOf: '2026-12-06',
    horizonWeeks: 4,
    source: {
      measure: 'GROSS_SHIPPED',
      quantityField: 'quantity',
      itemField: 'item_id',
      timestampField: 'posted_at',
      timeZone: 'Asia/Colombo',
    },
    coverage: {
      historyStart: '2026-09-28',
      cutoffExclusive: '2026-11-30',
      observedFrom: '2026-09-28',
      observedWeeks: 9,
      positiveWeeks: 9,
      shipmentRows: 9,
    },
    status: 'TOO_FEW_WEEKS',
    history: Array.from({ length: 9 }, (_, index) => ({
      weekStart: new Date(Date.UTC(2026, 8, 28 + 7 * index)).toISOString().slice(0, 10),
      quantity: index + 1,
      shipmentRows: 1,
    })),
    evaluation: null,
    method: null,
    forecast: [],
  };
  const html = renderToStaticMarkup(
    <MotionProvider>
      <ForecastEvidence result={result} />
    </MotionProvider>,
  );

  expect(html).toContain('aria-label="Historical and forecast weekly quantities"');
  expect(html).toContain('aria-label="Next page"');
  expect(html).toContain('of 9');
});
