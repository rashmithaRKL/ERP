import { text } from '../../lib/format';
import { escapeHtml, longDate } from '../receivables/statement';
import type { Company, Letter } from './api';

/**
 * Printable letters (V47). The subject and body were rendered by the server when the run was issued, from the tenant's
 * level texts and the customer's data (not the interface language), and are printed exactly as recorded. Every value
 * is escaped: customer names, addresses, references and level texts are data, never markup.
 */
function letterSection(letter: Letter, company: Company): string {
  const address = text(letter.billing_address)
    .split(/\r?\n/)
    .filter((line) => line.trim())
    .map((line) => `<p>${escapeHtml(line)}</p>`)
    .join('');
  return `<section class="letter"><header><div><h1>${escapeHtml(company.name)}</h1></div><div class="date">${escapeHtml(
    longDate(letter.as_of),
  )}</div></header><div class="to"><p><strong>${escapeHtml(letter.customer)}</strong></p>${address}</div><p class="subject">${escapeHtml(
    letter.subject,
  )}</p><div class="body">${escapeHtml(letter.body)}</div><footer>${escapeHtml(letter.run_number)} · ${escapeHtml(
    letter.level_name,
  )}</footer></section>`;
}

/** A self-contained HTML document with one page per letter, for `printHtml`. */
export function lettersHtml(letters: Letter[], company: Company, title: string): string {
  return `<!doctype html><html lang="en"><head><meta charset="utf-8"><title>${escapeHtml(title)}</title><style>
body{font:13px/1.55 system-ui,-apple-system,'Segoe UI',sans-serif;color:#1d2433;margin:0}
.letter{padding:36px 42px;page-break-after:always;break-after:page}
.letter:last-child{page-break-after:auto;break-after:auto}
header{display:flex;justify-content:space-between;gap:24px;border-bottom:2px solid #1d2433;padding-bottom:10px;margin-bottom:26px}
h1{font-size:20px;margin:0}.date{color:#4a5263;white-space:nowrap}
.to p{margin:1px 0}.subject{font-weight:700;margin:26px 0 14px}
.body{white-space:pre-wrap;overflow-wrap:anywhere}
footer{margin-top:30px;font-size:10px;color:#6b7383}
@media print{.letter{padding:0}}
</style></head><body>${letters.map((l) => letterSection(l, company)).join('')}</body></html>`;
}

/** The letter as plain text for the clipboard: subject, blank line, body. */
export const letterText = (letter: Pick<Letter, 'subject' | 'body'>) => `${letter.subject}\n\n${letter.body}`;

/**
 * A `mailto:` draft of the letter for the user's own mail program (nothing is sent by the application). Line breaks
 * become CRLF as RFC 6068 asks; long letters may be cut by some mail programs, so the drawer also offers the text to
 * copy.
 */
export function mailtoHref(letter: Pick<Letter, 'email' | 'subject' | 'body'>): string {
  const to = encodeURIComponent(text(letter.email).trim()).replace(/%40/g, '@');
  const crlf = (value: string) => encodeURIComponent(value.replace(/\r?\n/g, '\r\n'));
  return `mailto:${to}?subject=${crlf(letter.subject)}&body=${crlf(letter.body)}`;
}
