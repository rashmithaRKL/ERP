/**
 * V134: the short answer a phone shows before "Details". Sentences end at . ! ? (Sinhala uses the full stop too), but
 * not after "Rs." or a list number (": 1. Fish bun, 2. Tea bun"). Up to three sentences stay whole; a longer answer keeps
 * its first two, and a first sentence longer than `limit` is cut at a comma, with the whole answer under Details.
 */
const SENTENCE = /(?<=[.!?])(?<!\bRs\.)(?<!(?:^|[:,(]\s?)\d{1,3}\.)\s+(?=\S)/;

export function brief(text: string, limit = 240): { head: string; rest: string } {
  const value = text.trim();
  const [first, ...paragraphs] = value.split(/\n{2,}/);
  const sentences = first.split(SENTENCE);
  if (sentences.length <= 3 && first.length <= limit) return { head: first, rest: paragraphs.join('\n\n') };
  const head = sentences.length <= 3 ? first : sentences.slice(0, 2).join(' ');
  if (head.length <= limit) {
    const rest = [sentences.length <= 3 ? '' : sentences.slice(2).join(' '), ...paragraphs].filter(Boolean);
    return { head, rest: rest.join('\n\n') };
  }
  const cut = head.lastIndexOf(', ', limit);
  return { head: (cut > 40 ? head.slice(0, cut) : head.slice(0, limit)).trimEnd() + '…', rest: value };
}
