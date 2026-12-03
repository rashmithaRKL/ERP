import { useState } from 'react';
import { useInfiniteQuery } from '@tanstack/react-query';
import { Plus } from 'lucide-react';
import { useUrlParams } from '../../app/urlState';
import { useWorkspace } from '../../app/workspace';
import { Panel, Table } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { money, text, today } from '../../lib/format';
import { params, useDebounced } from '../admin/api';
import { LoadMore, QueryState, SearchBox, Tone } from '../admin/shared';
import { pct, TAX, useInvalidateTax } from './api';
import { WithholdingCertificate } from './WithholdingCertificate';

type Page = { items: Row[]; next: string; codes?: Row[] };

export function StatutoryWithholding() {
  const [search, setSearch] = useState('');
  const q = useDebounced(search);
  const [url, update] = useUrlParams();
  const certificate = url.get('whtCertificate');
  const show = url.get('whtShow') ?? 'all';
  const { openForm, data } = useWorkspace();
  const invalidate = useInvalidateTax();
  const partners = useInfiniteQuery({
    queryKey: [TAX, 'withholding-partners', q, show],
    initialPageParam: '',
    queryFn: ({ pageParam }) =>
      request<Page>(`/tax/withholding/partners${params({ q, show, after: pageParam })}`),
    getNextPageParam: (page) => page.next || undefined,
  });
  const certificates = useInfiniteQuery({
    queryKey: [TAX, 'certificates'],
    initialPageParam: '',
    queryFn: ({ pageParam }) =>
      request<Page>(`/tax/withholding/certificates${params({ before: pageParam })}`),
    getNextPageParam: (page) => page.next || undefined,
  });
  const suppliers = partners.data?.pages.flatMap((page) => page.items) ?? [];
  const issued = certificates.data?.pages.flatMap((page) => page.items) ?? [];
  const codes = partners.data?.pages[0]?.codes ?? [];
  const readOnly = data?.licence?.readOnly;

  function editProfile(row: Row) {
    openForm({
      title: `Withholding profile · ${row.name}`,
      description:
        'Enable withholding only after reviewing the supplier’s eligibility and applicable payments.',
      fields: [
        {
          name: 'subject',
          label: 'Subject to withholding',
          defaultValue: row.subject ? 'true' : 'false',
          options: [
            { value: 'true', label: 'Yes' },
            { value: 'false', label: 'No' },
          ],
        },
        {
          name: 'taxCodeId',
          label: 'Withholding rate code',
          optional: true,
          defaultValue: text(row.tax_code_id),
          options: [
            { value: '', label: 'Choose a code' },
            ...codes
              .filter((code) => code.active || code.id === row.tax_code_id)
              .map((code) => ({
                value: code.id,
                label: `${code.code} · ${code.name} · ${pct(code.current_rate)}`,
              })),
          ],
        },
        {
          name: 'exemptionReference',
          label: 'Exemption certificate reference',
          optional: true,
          defaultValue: text(row.exemption_reference),
        },
        {
          name: 'exemptionFrom',
          label: 'Valid from',
          type: 'date',
          optional: true,
          defaultValue: text(row.exemption_from),
        },
        {
          name: 'exemptionTo',
          label: 'Valid to',
          type: 'date',
          optional: true,
          defaultValue: text(row.exemption_to),
        },
      ],
      submit: 'Save profile',
      run: async (v, key) => {
        const result = await request(
          `/tax/withholding/partners/${encodeURIComponent(row.id)}`,
          {
            subject: v.subject === 'true',
            taxCodeId: v.taxCodeId || null,
            exemptionReference: v.exemptionReference.trim() || null,
            exemptionFrom: v.exemptionFrom || null,
            exemptionTo: v.exemptionTo || null,
          },
          key,
        );
        await invalidate();
        return result;
      },
    });
  }

  function createCode() {
    openForm({
      title: 'New withholding code',
      fields: [
        { name: 'code', label: 'Code' },
        { name: 'name', label: 'Name' },
        { name: 'rate', label: 'Rate (%)', type: 'number', min: '0.0001', step: '0.0001' },
        { name: 'effectiveFrom', label: 'Effective from', type: 'date', defaultValue: today() },
        {
          name: 'base',
          label: 'Calculate on',
          defaultValue: 'NET',
          options: [
            { value: 'NET', label: 'Allocated invoice value excluding tax' },
            { value: 'GROSS', label: 'Allocated invoice value including tax' },
          ],
        },
      ],
      submit: 'Create code',
      run: async (v, key) => {
        const result = await request(
          '/tax/withholding/codes',
          { ...v, code: v.code.trim().toUpperCase() },
          key,
        );
        await invalidate();
        return result;
      },
    });
  }

  return (
    <>
      <Panel
        title="Supplier withholding profiles"
        action={
          <button type="button" className="button secondary small" onClick={createCode} disabled={readOnly}>
            <Plus size={14} /> New withholding code
          </button>
        }
      >
        <div className="adm-toolbar">
          <div className="adm-filters">
            <SearchBox value={search} onChange={setSearch} placeholder="Search supplier or tax ID…" />
            <select
              aria-label="Withholding profiles"
              value={show}
              onChange={(e) => update({ whtShow: e.target.value })}
            >
              <option value="all">All suppliers</option>
              <option value="subject">Subject to withholding</option>
              <option value="exempt">Exemption recorded</option>
              <option value="expiring">Exemption expiring</option>
            </select>
          </div>
        </div>
        <QueryState pending={partners.isPending} error={partners.error} retry={() => partners.refetch()}>
          {suppliers.length ? (
            <>
              <Table
                compact
                label="Supplier withholding profiles"
                rows={suppliers}
                columns={[
                  { label: 'Supplier', key: 'name' },
                  { label: 'Tax ID', key: 'tax_id' },
                  {
                    label: 'Withholding',
                    render: (r) => (
                      <Tone tone={r.subject ? 'blue' : 'gray'}>{r.subject ? 'Subject' : 'Off'}</Tone>
                    ),
                  },
                  { label: 'Rate code', key: 'tax_code' },
                  { label: 'Exemption until', key: 'exemption_to' },
                  {
                    label: 'Actions',
                    render: (r) => (
                      <button
                        type="button"
                        className="text-button"
                        disabled={readOnly}
                        onClick={() => editProfile(r)}
                      >
                        Edit profile
                      </button>
                    ),
                  },
                ]}
              />
              <LoadMore query={partners} count={suppliers.length} />
            </>
          ) : (
            <p className="adm-note">No suppliers match these filters.</p>
          )}
        </QueryState>
      </Panel>
      <Panel title="Withholding certificates">
        <QueryState
          pending={certificates.isPending}
          error={certificates.error}
          retry={() => certificates.refetch()}
        >
          {issued.length ? (
            <>
              <Table
                compact
                label="Withholding certificates"
                rows={issued}
                onRow={(r) => update({ whtCertificate: r.id })}
                columns={[
                  { label: 'Certificate', key: 'number' },
                  { label: 'Supplier', key: 'supplier_name' },
                  { label: 'Payment', key: 'payment_number' },
                  { label: 'Payment date', key: 'payment_date' },
                  { label: 'Tax withheld', render: (r) => money(r.tax) },
                  {
                    label: 'Status',
                    render: (r) => (
                      <Tone tone={r.status === 'ISSUED' ? 'green' : 'gray'}>
                        {r.status === 'ISSUED' ? 'Issued' : 'Cancelled'}
                      </Tone>
                    ),
                  },
                ]}
              />
              <LoadMore query={certificates} count={issued.length} />
            </>
          ) : (
            <p className="adm-note">No withholding certificates have been issued.</p>
          )}
        </QueryState>
      </Panel>
      {certificate && (
        <WithholdingCertificate id={certificate} onClose={() => update({ whtCertificate: null })} />
      )}
    </>
  );
}
