import { describe, expect, it } from 'vitest';
import { brief } from './assistantBrief';

describe('Ask ERP short answer on a phone', () => {
  it('keeps an answer of up to three sentences whole', () => {
    const text = 'අද මුදල් වෙනස: ගණන් කළ මාරු 1 තුළ වෙනසක් නැත. මාරු 2 ක් තවම විවෘතයි, එබැවින් ඒවායේ මුදල් තවම ගණන් කර නැත.';
    expect(brief(text)).toEqual({ head: text, rest: '' });
  });

  it('does not end a sentence after Rs. or a list number', () => {
    const text =
      'Top: 1. Fish bun (Rs. 100), 2. Tea bun (Rs. 80). Waste was Rs. 50. Margin is fine. Two payments wait.';
    expect(brief(text)).toEqual({
      head: 'Top: 1. Fish bun (Rs. 100), 2. Tea bun (Rs. 80). Waste was Rs. 50.',
      rest: 'Margin is fine. Two payments wait.',
    });
  });

  it('cuts a long first sentence at a comma and keeps the whole answer for Details', () => {
    const list = Array.from(
      { length: 12 },
      (_, i) => `PKU-2026-${i} Customer ${i} (2026-12-28 11:00, ready)`,
    );
    const text = `Cake orders due this week (12): ${list.join(', ')}. Rs. 42,850 is still to be collected.`;
    const { head, rest } = brief(text);
    expect(head.length).toBeLessThanOrEqual(241);
    expect(head.endsWith('…')).toBe(true);
    expect(head.startsWith('Cake orders due this week (12): PKU-2026-0 Customer 0')).toBe(true);
    expect(rest).toBe(text);
  });

  it('moves later paragraphs under Details', () => {
    expect(brief('Short answer.\n\n- one\n- two')).toEqual({ head: 'Short answer.', rest: '- one\n- two' });
  });
});
