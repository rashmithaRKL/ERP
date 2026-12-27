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

function render(value: Answer, onAsk?: (question: string) => void, compact = false) {
  const turn: Turn = { id: 't1', question: 'Tax report', page: '/', answer: value };
  return renderToStaticMarkup(
    <MemoryRouter>
      <WorkspaceProvider value={{ openOrder: () => {} } as unknown as Workspace}>
        <AssistantReply
          turn={turn}
          canCount={false}
          saving={false}
          onCount={() => {}}
          onClose={() => {}}
          onAsk={onAsk}
          compact={compact}
        />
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

  it('turns example questions into buttons instead of repeating them as text', () => {
    const refusal: Answer = {
      ...answer,
      report: null,
      checkedAt: null,
      explanation: null,
      model: null,
      facts: [],
      sources: [],
      scope: 'OUT_OF_SCOPE',
      summary: "That's outside this system.\n\n- Which customers are overdue?\n- Show open sales orders",
      suggestions: ['Which customers are overdue?', 'Show open sales orders'],
      notice: 'I understood your question in Sinhala and answered in English.',
    };
    const html = render(refusal, () => {});
    expect(html).toContain('outside this system');
    expect(html).toContain('class="assistant-suggestion"');
    expect(html.match(/Which customers are overdue\?/g)).toHaveLength(1);
    expect(html).toContain('answered in English');
    expect(render(refusal).match(/Which customers are overdue\?/g)).toHaveLength(1);
    expect(render(refusal)).not.toContain('assistant-suggestion"');
  });

  it("answers in the question's language, short on a phone with the figures under Details", () => {
    const sinhala: Answer = {
      ...answer,
      report: null,
      explanation: null,
      model: null,
      language: 'si',
      summary:
        'ඉදිරි දින 7 තුළ භාරදිය යුතු කේක් ඇණවුම් 2 ක් ඇත: PKU-1 Kasun (2026-12-28 11:00, සූදානම්), PKU-2 Nethmi (2026-12-28 16:00, නිෂ්පාදනය වෙමින්). ඒවායින් තවම Rs. 42,850 ක් ලැබිය යුතුයි.',
      facts: [{ label: 'කේක් ඇණවුම්', value: '2' }],
      sources: [{ label: 'Point of sale → Cake orders', path: '/pos?tab=pickup-monitor', orderId: null }],
    };
    const desktop = render(sinhala);
    expect(desktop).toContain('<div lang="si">');
    expect(desktop).toContain('<dl class="assistant-facts" lang="si">');
    expect(desktop).not.toContain('<details');
    const phone = render(sinhala, undefined, true);
    expect(phone).toContain('<summary>විස්තර</summary>');
    expect(phone).toContain('ලැබිය යුතුයි');
    // The figures fold away; the link to the page stays in view.
    expect(phone.indexOf('assistant-facts')).toBeGreaterThan(phone.indexOf('<details'));
    expect(phone.indexOf('assistant-sources')).toBeGreaterThan(phone.indexOf('</details>'));
    expect(render({ ...sinhala, language: 'si-Latn' }, undefined, true)).toContain(
      '<summary>Details</summary>',
    );
  });
});
