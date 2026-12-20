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
  'CUSTOMER_WRITE_OFF_BATCH',
  'WRITE_OFF_REVERSAL',
  'SUPPLIER_PAYMENT',
  'SUPPLIER_WRITE_OFF',
  'SUPPLIER_WRITE_OFF_BATCH',
  'SUPPLIER_REFUND',
  'POS_SESSION_CLOSE',
] as const;
export const STATUSES = ['REQUESTED', 'APPROVED', 'USED', 'REJECTED', 'CANCELLED'] as const;
const writeOffLabels: Record<string, string> = {
  CUSTOMER_WRITE_OFF: 'single customer write-off',
  CUSTOMER_WRITE_OFF_BATCH: 'bulk customer write-off (one small-balance batch)',
  SUPPLIER_WRITE_OFF: 'single supplier write-off',
  SUPPLIER_WRITE_OFF_BATCH: 'bulk supplier write-off (one batch)',
};
export const label = (value: string) => writeOffLabels[value] ?? value.toLowerCase().replaceAll('_', ' ');
export const isBatch = (type: string) =>
  type === 'CUSTOMER_WRITE_OFF_BATCH' || type === 'SUPPLIER_WRITE_OFF_BATCH';
export const batchScope =
  'This approval covers all automatically posted write-offs in one batch for the selected date. It does not specify invoices or limit the total. Items requiring separate approval still go through that review.';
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
    (subjectId != null && (typeof subjectId !== 'string' || isBatch(documentType)))
  )
    return null;
  return { documentType, postingDate, ...(subjectId ? { subjectId } : {}) };
}
