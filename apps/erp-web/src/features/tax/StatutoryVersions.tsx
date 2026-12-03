import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { useWorkspace } from '../../app/workspace';
import { Overlay, Panel, Table } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { text } from '../../lib/format';
import { QueryState, Tone } from '../admin/shared';
import { pct, TAX, useInvalidateTax } from './api';

type Version = {
  id: string;
  title: string;
  status: string;
  effective_from: string;
  changes: string[];
  sources: string[];
};
type Regime = { code: string; country: string; versions: Version[] };
type Regimes = {
  regimes: Regime[];
  applications: Row[];
  disclaimer: string;
  following: { regime: string | null; version: string | null };
};
type Preview = {
  version: Version;
  can_apply: boolean;
  blocked_reason: string | null;
  codes: {
    code: string;
    action: string;
    components: {
      name: string;
      compound: boolean;
      levy_code: string | null;
      rates: { effective_from: string; rate: number; action: string; tenant_rate: number | null }[];
    }[];
  }[];
  settings: { setting: string; from: string | null; to: string }[];
};
const actions: Record<string, string> = {
  CREATE: 'Create',
  ADD_RATES: 'Add rates',
  KEPT: 'Keep workspace code',
  UNCHANGED: 'Unchanged',
  ADD: 'Add',
  PRESENT: 'Present',
  DIFFERS: 'Keep workspace rate',
  NOT_APPLIED: 'Keep workspace rates',
  SKIPPED_TAXED: 'Skip because tax is recorded',
};
const statuses: Record<string, string> = {
  APPLIED: 'Applied',
  EARLIER: 'Earlier',
  AVAILABLE: 'Available',
  UPCOMING: 'Upcoming',
  OTHER_REGIME: 'Other regime',
};

export function StatutoryVersions() {
  const [selection, setSelection] = useState<{ regime: string; version: Version }>();
  const query = useQuery({
    queryKey: [TAX, 'regimes'],
    queryFn: () => request<Regimes>('/tax/regimes'),
  });
  const data = query.data;
  const rows =
    data?.regimes.flatMap((r) =>
      r.versions.map((v) => ({
        id: `${r.code}-${v.id}`,
        regime: r.code,
        country: r.country,
        version: v.id,
        effective_from: v.effective_from,
        title: v.title,
        status: v.status,
      })),
    ) ?? [];
  return (
    <Panel title="Regime versions">
      <QueryState pending={query.isPending} error={query.error} retry={() => query.refetch()}>
        {data && (
          <>
            <p className="adm-note warning">{data.disclaimer}</p>
            {rows.length ? (
              <Table
                compact
                rows={rows}
                label="Country regime versions"
                columns={[
                  { label: 'Country', key: 'country' },
                  { label: 'Version', key: 'version' },
                  { label: 'Effective from', key: 'effective_from' },
                  { label: 'Changes', key: 'title' },
                  {
                    label: 'Status',
                    render: (r) => (
                      <Tone tone={r.status === 'APPLIED' ? 'green' : 'gray'}>{statuses[text(r.status)]}</Tone>
                    ),
                  },
                  {
                    label: 'Preview',
                    render: (r) => (
                      <button
                        className="text-button"
                        aria-label={`Preview ${r.country} version ${r.version}`}
                        onClick={() => {
                          const regime = data.regimes.find((entry) => entry.code === r.regime);
                          const version = regime?.versions.find((entry) => entry.id === r.version);
                          if (regime && version) setSelection({ regime: regime.code, version });
                        }}
                      >
                        Preview
                      </button>
                    ),
                  },
                ]}
              />
            ) : (
              <p className="adm-note">No regime versions are available.</p>
            )}
            {data.applications.length > 0 && (
              <>
                <h3>Application history</h3>
                <Table
                  compact
                  rows={data.applications}
                  label="Regime application history"
                  columns={[
                    { label: 'Version', render: (r) => `${r.regime} ${r.version}` },
                    { label: 'Applied', render: (r) => text(r.applied_at).substring(0, 10) },
                    { label: 'Applied by', key: 'applied_by' },
                    { label: 'Changes', key: 'summary' },
                  ]}
                />
              </>
            )}
          </>
        )}
      </QueryState>
      {selection && (
        <VersionPreview
          regime={selection.regime}
          version={selection.version}
          onClose={() => setSelection(undefined)}
        />
      )}
    </Panel>
  );
}

function VersionPreview({
  regime,
  version,
  onClose,
}: {
  regime: string;
  version: Version;
  onClose: () => void;
}) {
  const { openForm, refresh, data } = useWorkspace();
  const invalidate = useInvalidateTax();
  const path = `/tax/regimes/${encodeURIComponent(regime)}/versions/${encodeURIComponent(version.id)}`;
  const query = useQuery({
    queryKey: [TAX, 'regime-preview', regime, version.id],
    queryFn: () => request<Preview>(`${path}/preview`),
  });

  function apply() {
    openForm({
      title: `Apply ${regime} ${version.id}`,
      description: `Use the version effective ${version.effective_from}. Review its settings, codes and rates before applying.`,
      fields: [],
      submit: 'Apply version',
      run: async (_v, key) => {
        const result = await request(`${path}/apply`, {}, key);
        await Promise.all([invalidate(), refresh()]);
        onClose();
        return result;
      },
    });
  }

  return (
    <Overlay title={`Preview ${regime} ${version.id}`} subtitle={version.title} onClose={onClose} drawer wide>
      <QueryState pending={query.isPending} error={query.error} retry={() => query.refetch()}>
        {query.data && (
          <>
            <div className="drawer-body">
              <p>Effective from {version.effective_from}</p>
              {version.changes.length > 0 && (
                <ul>
                  {version.changes.map((change) => (
                    <li key={change}>{change}</li>
                  ))}
                </ul>
              )}
              {version.sources.length > 0 && (
                <details>
                  <summary>Sources to verify</summary>
                  <ul>
                    {version.sources.map((source) => (
                      <li key={source}>{source}</li>
                    ))}
                  </ul>
                </details>
              )}
              {query.data.settings.length > 0 && (
                <>
                  <h3>Settings</h3>
                  <ul>
                    {query.data.settings.map((row) => (
                      <li key={row.setting}>
                        {row.setting} · {row.from || 'Unset'} → {row.to}
                      </li>
                    ))}
                  </ul>
                </>
              )}
              <h3>Codes and rates</h3>
              {query.data.codes.map((code) => (
                <div className="tax-component tax-version-code" key={code.code}>
                  <h4>
                    {code.code} · {actions[code.action]}
                  </h4>
                  {code.components.map((part) => (
                    <div key={part.name}>
                      <strong>{part.name}</strong>
                      {part.levy_code && ` · Levy ${part.levy_code}`}
                      {part.compound && ' · Compound base'}
                      <ul>
                        {part.rates.map((rate) => (
                          <li key={rate.effective_from}>
                            {rate.effective_from} · {pct(rate.rate)} · {actions[rate.action]}
                            {rate.action === 'DIFFERS' && ` (${pct(rate.tenant_rate)})`}
                          </li>
                        ))}
                      </ul>
                    </div>
                  ))}
                </div>
              ))}
              {query.data.blocked_reason && <p className="adm-note">{query.data.blocked_reason}</p>}
            </div>
            <div className="dialog-footer">
              <button type="button" className="button secondary" onClick={onClose}>
                Close
              </button>
              {query.data.can_apply && (
                <button
                  type="button"
                  className="button primary"
                  onClick={apply}
                  disabled={data?.licence?.readOnly}
                >
                  Apply version
                </button>
              )}
            </div>
          </>
        )}
      </QueryState>
    </Overlay>
  );
}
