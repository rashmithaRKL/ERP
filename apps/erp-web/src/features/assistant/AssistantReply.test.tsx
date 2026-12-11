import { renderToStaticMarkup } from 'react-dom/server';
import { MemoryRouter } from 'react-router-dom';
import { describe, expect, it } from 'vitest';
import { WorkspaceProvider } from '../../app/workspace';
import type { Workspace } from '../../app/workspace';
import { AssistantReply } from './AssistantReply';
import type { Answer, Turn } from './AssistantReply';

const answer: Answer = {
  summary: 'Your tax report for year to date is ready.',
  explanation: 'Output VAT exceeded input VAT.\n\nKeep the export documents.',
  model: 'example/model:free',
  providerUnavailable: false,
  checkedAt: '2026-12-11T04:00:00Z',
  facts: [{ label: 'Net VAT payable', value: 'LKR 180.00' }],
  sources: [{ label: 'Taxes', path: '/accounting?tab=taxes', orderId: null }],
  steps: [],
  action: null,
  report: {
    id: 'report-1',
    kind: 'TAX',
    title: 'Tax report',
    period: 'Year to date (1 Jan 2026 – 11 Dec 2026)',
    findings: ['Output VAT exceeds input VAT by LKR 180.00, which is payable for the period.'],
    tables: ['Tax by code (LKR)', 'Monthly VAT (LKR)'],
    fileName: 'tax-report-2026-01-01-to-2026-12-11.pdf',
    expiresAt: '2026-12-11T05:00:00Z',
  },
};

function render(value: Answer) {
  const turn: Turn = { id: 't1', question: 'Tax report', page: '/', answer: value };
  return renderToStaticMarkup(
    <MemoryRouter>
      <WorkspaceProvider value={{ openOrder: () => {} } as unknown as Workspace}>
        <AssistantReply turn={turn} canCount={false} saving={false} onCount={() => {}} onClose={() => {}} />
      </WorkspaceProvider>
    </MemoryRouter>,
  );
}

describe('Ask ERP report reply', () => {
  it('shows the report card, key figures, findings and the AI analysis openly', () => {
    const html = render(answer);
    expect(html).toContain('Download PDF');
    expect(html).toContain('Includes Tax by code (LKR), Monthly VAT (LKR).');
    expect(html).toContain('Key figures');
    expect(html).toContain('Findings');
    expect(html).toContain('AI analysis');
    expect(html).toContain('Keep the export documents.');
    expect(html).not.toContain('<details');
  });

  it('keeps ordinary answers unchanged', () => {
    const html = render({ ...answer, report: null });
    expect(html).not.toContain('Download PDF');
    expect(html).toContain('ERP facts');
    expect(html).toContain('<details');
  });
});
