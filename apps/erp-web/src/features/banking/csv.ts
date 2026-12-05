/**
 * Bank statement files (V50), read entirely in the browser: a small RFC 4180 CSV reader (quoted cells, doubled quotes,
 * CRLF/LF, a BOM, comma/semicolon/tab delimiters) and a mirror of the server's mapping rules
 * (`StatementParser.java`) for the live preview. The server re-validates every row on preview and import; its result
 * is the one that counts.
 */

export const DATE_FORMATS = [
  'yyyy-MM-dd',
  'dd/MM/yyyy',
  'MM/dd/yyyy',
  'd/M/yyyy',
  'M/d/yyyy',
  'dd-MM-yyyy',
  'dd.MM.yyyy',
  'yyyy/MM/dd',
  'dd MMM yyyy',
  'dd-MMM-yyyy',
] as const;

/** At most this many rows (header rows included) per import, as on the server. */
export const MAX_ROWS = 5000;
/** Statement files above this size are refused before reading. */
export const MAX_FILE_BYTES = 2 * 1024 * 1024;

/** Column numbers are 0-based; null = not in the file. Same shape as `BankingCommands.Mapping`. */
export type Mapping = {
  skipRows: number;
  dateFormat: string;
  dateColumn: number;
  descriptionColumn: number | null;
  referenceColumn: number | null;
  amountMode: 'SIGNED' | 'DEBIT_CREDIT';
  amountColumn: number | null;
  debitColumn: number | null;
  creditColumn: number | null;
  balanceColumn: number | null;
  decimalSeparator: '.' | ',';
};

export type ParsedRow = {
  row: number;
  date: string | null;
  description: string;
  reference: string;
  amount: number | null;
  balance: number | null;
  error: string | null;
};

/** The delimiter used most often outside quotes on the first lines: comma, semicolon or tab. */
export function detectDelimiter(text: string): ',' | ';' | '\t' {
  const sample = text.split(/\r?\n/).slice(0, 10).join('\n');
  let best: ',' | ';' | '\t' = ',';
  let bestCount = -1;
  for (const d of [',', ';', '\t'] as const) {
    let count = 0;
    let quoted = false;
    for (const ch of sample) {
      if (ch === '"') quoted = !quoted;
      else if (ch === d && !quoted) count++;
    }
    if (count > bestCount) {
      best = d;
      bestCount = count;
    }
  }
  return best;
}

/** Splits CSV text into rows of cells. Blank trailing lines are dropped; cells keep their inner spaces. */
export function parseCsv(input: string, delimiter = detectDelimiter(input)): string[][] {
  const text = input.charCodeAt(0) === 0xfeff ? input.slice(1) : input;
  const rows: string[][] = [];
  let row: string[] = [];
  let cell = '';
  let quoted = false;
  for (let i = 0; i < text.length; i++) {
    const ch = text[i];
    if (quoted) {
      if (ch === '"') {
        if (text[i + 1] === '"') {
          cell += '"';
          i++;
        } else quoted = false;
      } else cell += ch;
    } else if (ch === '"' && cell.trim() === '') {
      cell = '';
      quoted = true;
    } else if (ch === delimiter) {
      row.push(cell);
      cell = '';
    } else if (ch === '\n' || ch === '\r') {
      if (ch === '\r' && text[i + 1] === '\n') i++;
      row.push(cell);
      rows.push(row);
      row = [];
      cell = '';
    } else cell += ch;
  }
  if (cell !== '' || row.length > 0) {
    row.push(cell);
    rows.push(row);
  }
  while (rows.length && rows[rows.length - 1].every((c) => c.trim() === '')) rows.pop();
  return rows;
}

const MONTHS = ['JAN', 'FEB', 'MAR', 'APR', 'MAY', 'JUN', 'JUL', 'AUG', 'SEP', 'OCT', 'NOV', 'DEC'];

/** `yyyy-MM-dd` for a valid date in `format` (strict: no 31 February, exact field widths), else null. */
export function parseDate(raw: string, format: string): string | null {
  const tokens = format.match(/yyyy|MMM|MM|M|dd|d|[^A-Za-z]+/g) ?? [];
  let pattern = '^';
  const order: string[] = [];
  for (const t of tokens) {
    if (t === 'yyyy') pattern += '(\\d{4})';
    else if (t === 'MMM') pattern += '([A-Za-z]{3})';
    else if (t === 'MM' || t === 'dd') pattern += '(\\d{2})';
    else if (t === 'M' || t === 'd') pattern += '(\\d{1,2})';
    else {
      pattern += t.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
      continue;
    }
    order.push(t);
  }
  const match = new RegExp(`${pattern}$`).exec(raw.trim());
  if (!match) return null;
  let year = 0;
  let month = 0;
  let day = 0;
  order.forEach((t, i) => {
    const v = match[i + 1];
    if (t === 'yyyy') year = Number(v);
    else if (t === 'MMM') month = MONTHS.indexOf(v.toUpperCase()) + 1;
    else if (t.startsWith('M')) month = Number(v);
    else day = Number(v);
  });
  if (month < 1 || month > 12 || day < 1) return null;
  const last = new Date(Date.UTC(year, month, 0)).getUTCDate();
  if (day > last) return null;
  return `${String(year).padStart(4, '0')}-${String(month).padStart(2, '0')}-${String(day).padStart(2, '0')}`;
}

const CURRENCY = /^(LKR|RS\.?|USD|EUR|GBP|\$|€|£)\s*|\s*(LKR|RS\.?)$/i;

/**
 * A signed amount (cents precision) or null for an empty cell; throws with a message for text that is not an amount.
 * Understands a leading/trailing minus, parentheses, DR/CR suffixes (DR = money out), currency codes, spaces,
 * apostrophes and the thousands separator that is not `decimal`.
 */
export function parseAmount(raw: string | undefined, decimal: '.' | ','): number | null {
  let s = (raw ?? '').replace(/ /g, ' ').trim();
  if (!s) return null;
  const original = s;
  let negative = false;
  const upper = s.toUpperCase();
  if (upper.endsWith('DR')) {
    negative = true;
    s = s.slice(0, -2).trim();
  } else if (upper.endsWith('CR')) s = s.slice(0, -2).trim();
  if (s.startsWith('(') && s.endsWith(')')) {
    negative = !negative;
    s = s.slice(1, -1).trim();
  }
  if (s.startsWith('-')) {
    negative = !negative;
    s = s.slice(1).trim();
  } else if (s.startsWith('+')) s = s.slice(1).trim();
  else if (s.endsWith('-')) {
    negative = !negative;
    s = s.slice(0, -1).trim();
  }
  s = s.replace(CURRENCY, '').trim();
  if (s.startsWith('-')) {
    negative = !negative;
    s = s.slice(1).trim();
  }
  const thousands = decimal === ',' ? '.' : ',';
  s = s.replaceAll(' ', '').replaceAll("'", '').replaceAll(thousands, '');
  if (decimal === ',') s = s.replace(',', '.');
  if (!s) return null;
  if (!/^\d+(\.\d+)?$/.test(s)) throw new Error(`"${original}" is not an amount`);
  const dot = s.indexOf('.');
  if (dot >= 0 && s.length - dot - 1 > 2)
    throw new Error(`"${original}" has more than two decimals; check the decimal separator (${decimal})`);
  if ((dot >= 0 ? dot : s.length) > 12) throw new Error(`"${original}" is too large`);
  const value = Math.round(Number(s) * 100) / 100;
  return negative && value !== 0 ? -value : value;
}

const cellAt = (cells: string[], column: number | null) =>
  column == null || column >= cells.length ? '' : (cells[column] ?? '').replace(/ /g, ' ').trim();

/** Applies `m` to `rows` like the server: header rows and blank rows skipped, row numbers 1-based. */
export function applyMapping(m: Mapping, rows: string[][]): ParsedRow[] {
  const out: ParsedRow[] = [];
  for (let i = m.skipRows; i < rows.length; i++) {
    const cells = rows[i] ?? [];
    if (cells.every((c) => !c || !c.trim())) continue;
    const row = i + 1;
    const description = cellAt(cells, m.descriptionColumn).slice(0, 500);
    const reference = cellAt(cells, m.referenceColumn).slice(0, 200);
    const rawDate = cellAt(cells, m.dateColumn);
    const date = rawDate ? parseDate(rawDate, m.dateFormat) : null;
    const base = { row, description, reference, amount: null, balance: null };
    if (!date) {
      out.push({
        ...base,
        date: null,
        error: rawDate
          ? `Row ${row}: "${rawDate}" is not a date in the format ${m.dateFormat}`
          : `Row ${row}: the date is missing`,
      });
      continue;
    }
    try {
      let amount: number;
      if (m.amountMode === 'SIGNED') {
        if (m.amountColumn == null) throw new Error('Choose the amount column');
        amount = parseAmount(cellAt(cells, m.amountColumn), m.decimalSeparator) ?? 0;
      } else {
        if (m.debitColumn == null || m.creditColumn == null)
          throw new Error('Choose the debit (money out) and credit (money in) columns');
        const debit = parseAmount(cellAt(cells, m.debitColumn), m.decimalSeparator);
        const credit = parseAmount(cellAt(cells, m.creditColumn), m.decimalSeparator);
        const hasDebit = !!debit;
        const hasCredit = !!credit;
        if (hasDebit && hasCredit) throw new Error('the row has both a debit and a credit amount');
        amount = hasDebit ? -Math.abs(debit!) : hasCredit ? Math.abs(credit!) : 0;
      }
      const balance =
        m.balanceColumn == null ? null : parseAmount(cellAt(cells, m.balanceColumn), m.decimalSeparator);
      out.push({ ...base, date, amount, balance, error: null });
    } catch (e) {
      out.push({ ...base, date, error: `Row ${row}: ${(e as Error).message}` });
    }
  }
  return out;
}

const HEADER_HINTS: Record<string, RegExp> = {
  date: /date|txn|value|posted/i,
  description: /desc|narr|particular|detail|transaction|remark|memo/i,
  reference: /ref|cheque|chq|doc|instrument/i,
  debit: /debit|withdraw|money out|paid out|dr\b/i,
  credit: /credit|deposit|money in|paid in|cr\b/i,
  amount: /amount|value|sum/i,
  balance: /balance|bal\b/i,
};

/** A starting mapping from the first row (when it looks like a header) and the first data row's date shape. */
export function guessMapping(rows: string[][]): Mapping {
  const header = rows[0] ?? [];
  const find = (key: string, skip: number[] = []) => {
    const i = header.findIndex((h, index) => !skip.includes(index) && HEADER_HINTS[key].test(h));
    return i >= 0 ? i : null;
  };
  const isHeader =
    header.some((h) => /[A-Za-z]{3,}/.test(h)) && !header.some((h) => /^\d{1,4}[-/.]\d/.test(h));
  const date = find('date') ?? 0;
  const balance = find('balance');
  const debit = find('debit', [date]);
  const credit = find('credit', [date, ...(debit == null ? [] : [debit])]);
  const taken = [date, balance, debit, credit].filter((v): v is number => v != null);
  const description = find('description', taken);
  const reference = find('reference', [...taken, ...(description == null ? [] : [description])]);
  const amount = find('amount', [...taken, ...(description == null ? [] : [description])]);
  const sample = cellAt(rows[isHeader ? 1 : 0] ?? [], date);
  const dateFormat = DATE_FORMATS.find((f) => parseDate(sample, f)) ?? 'yyyy-MM-dd';
  const commaDecimal = rows
    .slice(isHeader ? 1 : 0, 20)
    .some((r) => r.some((c) => /^-?\d{1,3}(\.\d{3})*,\d{2}$/.test(c.trim())));
  const split = debit != null && credit != null;
  return {
    skipRows: isHeader ? 1 : 0,
    dateFormat,
    dateColumn: date,
    descriptionColumn: description ?? (header.length > 1 ? 1 : null),
    referenceColumn: reference,
    amountMode: split ? 'DEBIT_CREDIT' : 'SIGNED',
    amountColumn: split ? null : (amount ?? (header.length > 2 ? 2 : null)),
    debitColumn: split ? debit : null,
    creditColumn: split ? credit : null,
    balanceColumn: balance,
    decimalSeparator: commaDecimal ? ',' : '.',
  };
}

/** A saved template applies only when its columns exist in this file. */
export function fitsFile(m: Mapping, rows: string[][]): boolean {
  const width = Math.max(0, ...rows.slice(0, 20).map((r) => r.length));
  return [
    m.dateColumn,
    m.descriptionColumn,
    m.referenceColumn,
    m.amountColumn,
    m.debitColumn,
    m.creditColumn,
    m.balanceColumn,
  ].every((c) => c == null || c < width);
}
