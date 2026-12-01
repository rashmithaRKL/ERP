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
