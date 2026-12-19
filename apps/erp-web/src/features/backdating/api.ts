export const DOCUMENT_TYPES = [
  'MANUAL_JOURNAL',
  'JOURNAL_REVERSAL',
  'CUSTOMER_INVOICE',
  'CUSTOMER_CREDIT_NOTE',
  'CUSTOMER_RECEIPT',
  'RECEIPT_ALLOCATION',
  'RECEIPT_REVERSAL',
  'CUSTOMER_REFUND',
  'REFUND_REVERSAL',
  'CUSTOMER_WRITE_OFF',
  'WRITE_OFF_REVERSAL',
  'SUPPLIER_PAYMENT',
  'SUPPLIER_WRITE_OFF',
  'SUPPLIER_REFUND',
  'POS_SESSION_CLOSE',
] as const;
export const STATUSES = ['REQUESTED', 'APPROVED', 'USED', 'REJECTED', 'CANCELLED'] as const;
export const label = (value: string) => value.toLowerCase().replaceAll('_', ' ');
export type Settings = {
  enabled: boolean;
  windowDays: number;
  windowStart: string | null;
  today: string;
  updatedByName: string | null;
  updatedAt: string | null;
};
export function requestDetails(problem: Record<string, unknown>) {
  const { documentType, postingDate, subjectId } = problem;
  if (
    typeof documentType !== 'string' ||
    !DOCUMENT_TYPES.includes(documentType as (typeof DOCUMENT_TYPES)[number]) ||
    typeof postingDate !== 'string' ||
    !/^\d{4}-\d{2}-\d{2}$/.test(postingDate) ||
    (subjectId != null && typeof subjectId !== 'string')
  )
    return null;
  return { documentType, postingDate, ...(subjectId ? { subjectId } : {}) };
}
