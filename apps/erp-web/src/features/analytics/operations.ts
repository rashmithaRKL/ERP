import { request } from '../../lib/api';

export type DateRange = { from: string; to: string };

export type OperationCounts = {
  salesOrders: number;
  productionPostings: number;
  deliveryLines: number;
  inspectionsPassed: number;
  inspectionsFailed: number;
};

export type OperationsReport = DateRange & {
  timezone: string;
  totals: OperationCounts;
  daily: { date: string; counts: OperationCounts }[];
};

export const metrics = {
  salesOrders: 'Sales orders created',
  productionPostings: 'Production postings',
  deliveryLines: 'Delivery lines posted',
  inspectionsPassed: 'Inspections passed',
  inspectionsFailed: 'Inspections failed',
} satisfies Record<keyof OperationCounts, string>;

const dayMilliseconds = 86_400_000;

function businessDateTimestamp(value: string) {
  if (!/^(?!0000)\d{4}-\d{2}-\d{2}$/.test(value)) return NaN;
  const timestamp = Date.parse(value);
  if (!Number.isFinite(timestamp) || new Date(timestamp).toISOString().slice(0, 10) !== value) return NaN;
  return timestamp;
}

export function validOperationsRange(range: DateRange, today: string) {
  const days = (businessDateTimestamp(range.to) - businessDateTimestamp(range.from)) / dayMilliseconds + 1;
  return days >= 1 && days <= 366 && range.to <= today;
}

export function readOperationsRange(params: URLSearchParams, defaultRange: DateRange): DateRange {
  const candidate = { from: params.get('from') ?? '', to: params.get('to') ?? '' };
  return validOperationsRange(candidate, defaultRange.to) ? candidate : defaultRange;
}

const reportDate = new Intl.DateTimeFormat('en-GB', {
  day: 'numeric',
  month: 'short',
  year: 'numeric',
  timeZone: 'UTC',
});

export function displayBusinessDate(day: string) {
  return reportDate.format(new Date(day));
}

export function loadOperations(range: DateRange) {
  const params = new URLSearchParams(range);
  return request<OperationsReport>(`/analytics/operations?${params}`);
}
