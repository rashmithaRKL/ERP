import { describe, expect, it } from 'vitest';
import { requestDetails } from './api';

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
  it.each([
    {},
    { documentType: 'UNKNOWN', postingDate: '2026-10-01' },
    { documentType: 'CUSTOMER_RECEIPT', postingDate: 'yesterday' },
    { documentType: 'CUSTOMER_RECEIPT', postingDate: '2026-10-01', subjectId: {} },
  ])('refuses malformed posting identity %j', (problem) => {
    expect(requestDetails(problem)).toBeNull();
  });
});
