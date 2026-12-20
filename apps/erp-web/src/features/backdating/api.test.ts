import { describe, expect, it } from 'vitest';
import { isBatch, label, requestDetails } from './api';

describe('backdating refusal request details', () => {
  it('preserves the refused posting identity without copying server messages into the command', () => {
    expect(
      requestDetails({
        documentType: 'CUSTOMER_RECEIPT',
        subjectId: 'customer-1',
        postingDate: '2026-10-01',
        detail: 'refused',
        pendingRequestId: null,
      }),
    ).toEqual({ documentType: 'CUSTOMER_RECEIPT', subjectId: 'customer-1', postingDate: '2026-10-01' });
  });
  it('allows an approval covering a posting with no subject', () => {
    expect(
      requestDetails({ documentType: 'CUSTOMER_WRITE_OFF', postingDate: '2026-10-01', subjectId: null }),
    ).toEqual({ documentType: 'CUSTOMER_WRITE_OFF', postingDate: '2026-10-01' });
  });
  it.each(['CUSTOMER_WRITE_OFF', 'SUPPLIER_WRITE_OFF'])(
    'keeps single and bulk %s approvals distinct',
    (single) => {
      const documentType = single + '_BATCH';
      const identity = { documentType, postingDate: '2026-10-01' };
      expect(isBatch(single)).toBe(false);
      expect(isBatch(documentType)).toBe(true);
      expect(label(single)).toContain('single');
      expect(label(documentType)).toContain('bulk');
      expect(requestDetails({ ...identity, subjectId: null })).toEqual(identity);
      expect(requestDetails({ ...identity, subjectId: 'one-draft' })).toBeNull();
    },
  );
  it.each([
    {},
    { documentType: 'UNKNOWN', postingDate: '2026-10-01' },
    { documentType: 'CUSTOMER_RECEIPT', postingDate: 'yesterday' },
    { documentType: 'CUSTOMER_RECEIPT', postingDate: '2026-10-01', subjectId: {} },
  ])('refuses malformed posting identity %j', (problem) => {
    expect(requestDetails(problem)).toBeNull();
  });
});
