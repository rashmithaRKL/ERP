import { describe, expect, it } from 'vitest';
import { isQueueablePath } from '../offline/transport';
import {
  applyMapping,
  detectDelimiter,
  fitsFile,
  guessMapping,
  parseAmount,
  parseCsv,
  parseDate,
} from './csv';
import type { Mapping } from './csv';

describe('bank statement CSV', () => {
  it('reads quoted cells, doubled quotes, CRLF, a BOM and other delimiters', () => {
    const text = '﻿Date,Description,Amount\r\n2026-11-03,"Cheque, ""1001""",-1200.00\r\n\r\n';
    expect(parseCsv(text)).toEqual([
      ['Date', 'Description', 'Amount'],
      ['2026-11-03', 'Cheque, "1001"', '-1200.00'],
    ]);
    expect(detectDelimiter('a;b;c\n1;2;3')).toBe(';');
    expect(detectDelimiter('a\tb\n1\t2')).toBe('\t');
    expect(parseCsv('03.11.2026;Fee;"1.234,50"\n', ';')).toEqual([['03.11.2026', 'Fee', '1.234,50']]);
    expect(parseCsv('a,"multi\nline",c')).toEqual([['a', 'multi\nline', 'c']]);
  });

  it('parses dates strictly in the chosen format', () => {
    expect(parseDate('03/11/2026', 'dd/MM/yyyy')).toBe('2026-11-03');
    expect(parseDate('11/03/2026', 'MM/dd/yyyy')).toBe('2026-11-03');
    expect(parseDate('3/11/2026', 'd/M/yyyy')).toBe('2026-11-03');
    expect(parseDate('03 nov 2026', 'dd MMM yyyy')).toBe('2026-11-03');
    expect(parseDate('03-NOV-2026', 'dd-MMM-yyyy')).toBe('2026-11-03');
    expect(parseDate('03.11.2026', 'dd.MM.yyyy')).toBe('2026-11-03');
    expect(parseDate('31/02/2026', 'dd/MM/yyyy')).toBeNull();
    expect(parseDate('2026-11-03', 'dd/MM/yyyy')).toBeNull();
    expect(parseDate('29/02/2028', 'dd/MM/yyyy')).toBe('2028-02-29');
  });

  it('parses amounts with either decimal separator and sign conventions', () => {
    expect(parseAmount('1,234.50', '.')).toBe(1234.5);
    expect(parseAmount('1.234,50', ',')).toBe(1234.5);
    expect(parseAmount('(1,000.00)', '.')).toBe(-1000);
    expect(parseAmount('250.00 DR', '.')).toBe(-250);
    expect(parseAmount('250.00 CR', '.')).toBe(250);
    expect(parseAmount('Rs. 75', '.')).toBe(75);
    expect(parseAmount('12-', '.')).toBe(-12);
    expect(parseAmount('  ', '.')).toBeNull();
    expect(() => parseAmount('1.234', '.')).toThrow(/more than two decimals/);
    expect(() => parseAmount('abc', '.')).toThrow(/is not an amount/);
  });

  it('maps signed and debit/credit statements like the server', () => {
    const signed: Mapping = {
      skipRows: 1,
      dateFormat: 'yyyy-MM-dd',
      dateColumn: 0,
      descriptionColumn: 1,
      referenceColumn: 2,
      amountMode: 'SIGNED',
      amountColumn: 3,
      debitColumn: null,
      creditColumn: null,
      balanceColumn: 4,
      decimalSeparator: '.',
    };
    const rows = parseCsv(
      'Date,Text,Ref,Amount,Balance\n2026-11-03,Deposit,RCT-1,"5,000.00","6,000.00"\n,,,,\n2026-13-01,Bad,,1,\n',
    );
    const parsed = applyMapping(signed, rows);
    expect(parsed).toHaveLength(2);
    expect(parsed[0]).toMatchObject({ row: 2, date: '2026-11-03', amount: 5000, balance: 6000, error: null });
    expect(parsed[1].error).toMatch(/Row 4: "2026-13-01" is not a date/);

    const split: Mapping = {
      ...signed,
      dateFormat: 'dd/MM/yyyy',
      amountMode: 'DEBIT_CREDIT',
      amountColumn: null,
      debitColumn: 3,
      creditColumn: 4,
      balanceColumn: 5,
    };
    const bank = parseCsv(
      'Txn date,Narration,Ref,Withdrawals,Deposits,Balance\n03/11/2026,Cheque,1001,"5,000.00",,"95,000.00"\n04/11/2026,Both,,1,2,\n',
    );
    const out = applyMapping(split, bank);
    expect(out[0].amount).toBe(-5000);
    expect(out[1].error).toMatch(/both a debit and a credit/);
  });

  it('guesses a mapping from a typical bank header', () => {
    const rows = parseCsv(
      'Txn date,Narration,Cheque/Ref,Withdrawals,Deposits,Balance\n03/11/2026,Cheque,1001,"5,000.00",,"95,000.00"\n',
    );
    const m = guessMapping(rows);
    expect(m).toMatchObject({
      skipRows: 1,
      dateFormat: 'dd/MM/yyyy',
      dateColumn: 0,
      descriptionColumn: 1,
      referenceColumn: 2,
      amountMode: 'DEBIT_CREDIT',
      debitColumn: 3,
      creditColumn: 4,
      balanceColumn: 5,
      decimalSeparator: '.',
    });
    expect(fitsFile(m, rows)).toBe(true);
    expect(fitsFile({ ...m, balanceColumn: 9 }, rows)).toBe(false);
  });

  it('never queues bank reconciliation writes offline (V43)', () => {
    for (const path of [
      '/banking/accounts',
      '/banking/accounts/abc/imports',
      '/banking/accounts/abc/matches',
      '/banking/matches/abc/unmatch',
      '/banking/statement-lines/abc/journal',
      '/banking/reconciliations/abc/finalise',
    ])
      expect(isQueueablePath(path)).toBe(false);
  });
});
