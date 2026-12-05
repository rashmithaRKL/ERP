import { useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useWorkspace } from '../../app/workspace';
import { request } from '../../lib/api';
import type { Row, Value } from '../../lib/api';
import { text } from '../../lib/format';
import { RECEIVABLES } from '../receivables/api';

/**
 * Query-key prefix of every dunning read (V47). It sits under the receivables prefix, so a receipt, credit note or
 * reversal (which invalidates `receivables`) also refreshes the dunning preview, holds and customer histories.
 */
export const DUNNING = [RECEIVABLES, 'dunning'] as const;

/** Who previews and issues runs, keeps the levels, blocks, disputes and lifts holds (ADMIN always). */
export const DUNNERS = ['FINANCE'];
/** Who reads runs, letters, customer histories, blocks, disputes and holds (ADMIN always). */
export const DUNNING_READERS = ['FINANCE', 'SALES'];

/** A plain record of a dunning read (rows without an `id` of their own). */
export type Rec = Record<string, Value>;

export type DunningLevel = {
  id: string | null;
  level_no: number;
  name: string;
  days_overdue: number;
  min_amount: Value;
  subject: string;
  body: string;
  place_hold: boolean;
};

/** `GET /dunning/levels`. */
export type Levels = { items: DunningLevel[]; placeholders: string[] };

/** One customer of a preview: the proposed level and every overdue invoice the letter will list. */
export type Proposal = {
  customer_id: string;
  customer: string;
  email: string | null;
  level_id: string;
  level_no: number;
  level_name: string;
  place_hold: boolean;
  on_hold: boolean;
  previous_level_no: number;
  invoice_count: number;
  total: Value;
  oldest_due_date: string;
  max_days_overdue: number;
  invoices: Rec[];
};

/** `GET /dunning/preview?asOf=`. */
export type Preview = {
  asOf: string;
  levels: Rec[];
  customers: Proposal[];
  /** Customers with overdue invoices and no letter now: BLOCKED, BELOW_MINIMUM or UP_TO_DATE. */
  held_back: Rec[];
  /** Overdue invoices left out because of an open dispute. */
  disputed: Rec[];
  totals: { customers: number; amount: Value; holds: number };
};

/** One letter in full (`GET /dunning/runs/{id}/letters`, `GET /dunning/letters/{id}`). */
export type Letter = {
  id: string;
  run_id: string;
  run_number: string;
  as_of: string;
  customer_id: string;
  customer: string;
  billing_address: string | null;
  email: string | null;
  level_no: number;
  level_name: string;
  subject: string;
  body: string;
  invoice_count: number;
  total_amount: Value;
  hold_placed: boolean;
  created_at: string;
  lines: Rec[];
};

export type Company = { name: string; currency: string };

/** `GET /dunning/runs/{id}/letters`. */
export type RunLetters = { run: Row; company: Company; letters: Letter[] };

/** `GET /dunning/customers/{id}`. */
export type CustomerDunning = {
  customer: Row;
  hold: Row | null;
  holds: Row[];
  block: Row | null;
  blocks: Row[];
  letters: Row[];
  invoices: Row[];
};

/** `GET /dunning/customers/{id}/hold`. */
export type HoldStatus = { customer_id: string; customer: string; dunning_hold: boolean; hold: Row | null };

/** The body of `POST /dunning/levels` for one level (`id` null for a new level). */
export type LevelBody = {
  id: string | null;
  name: string;
  daysOverdue: number;
  minAmount: string;
  subject: string;
  body: string;
  placeHold: boolean;
};

export function useLevels() {
  return useQuery({
    queryKey: [...DUNNING, 'levels'],
    queryFn: () => request<Levels>('/dunning/levels'),
  });
}

export function useCustomerDunning(customerId: string) {
  return useQuery({
    queryKey: [...DUNNING, 'customer', customerId],
    queryFn: () => request<CustomerDunning>(`/dunning/customers/${encodeURIComponent(customerId)}`),
    enabled: !!customerId,
  });
}

/**
 * Runs a dunning command and refreshes every dunning read (preview, runs, holds, histories, the sales order hold
 * notice) and the shared state (Collections summary and attention counts).
 */
export function useDunningCommand() {
  const qc = useQueryClient();
  const { notify, refresh } = useWorkspace();
  const [busy, setBusy] = useState(false);
  async function run<T = Row>(url: string, body: unknown, key: string, success?: string): Promise<T> {
    setBusy(true);
    try {
      const result = await request<T>(url, body ?? {}, key);
      await Promise.all([qc.invalidateQueries({ queryKey: [...DUNNING] }), refresh()]);
      if (success) notify(success);
      return result;
    } finally {
      setBusy(false);
    }
  }
  return { run, busy };
}

/** Why a customer with overdue invoices gets no letter now, in words. */
export const HELD_BACK: Record<string, string> = {
  BLOCKED: 'Blocked',
  BELOW_MINIMUM: 'Below minimum',
  UP_TO_DATE: 'Already sent',
};

/** `L2 · Second notice`. */
export const levelLabel = (no: unknown, name: unknown) => `L${text(no)} · ${text(name)}`;
