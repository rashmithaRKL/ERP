import { ArrowRight, Pencil } from 'lucide-react';
import { Link } from 'react-router-dom';
import { useWorkspace } from '../../app/workspace';
import { Empty, Panel, Table } from '../../components';
import { request } from '../../lib/api';
import { text } from '../../lib/format';
import { READ_ONLY_HINT } from '../licensing/licence';
import { useInvalidateAdmin } from './api';
import { QueryState } from './shared';
import { siteAccessPath, useSiteCatalog } from './siteAccess';

export function SiteAccessTab() {
  const { user, data, openForm } = useWorkspace();
  const catalog = useSiteCatalog();
  const invalidate = useInvalidateAdmin();
  const readOnly = !!data?.licence?.readOnly;
  return (
    <Panel
      title="Sites and warehouses"
      subtitle={text(data?.company.name || user.tenant.name)}
      action={
        <Link className="button secondary small" to="/settings?tab=users">
          Manage user access <ArrowRight size={14} />
        </Link>
      }
    >
      <QueryState pending={catalog.isPending} error={catalog.error} retry={() => catalog.refetch()}>
        {catalog.data?.sites.length ? (
          <Table
            rows={catalog.data.sites}
            compact
            columns={[
              { label: 'Site', render: (site) => <strong>{text(site.name)}</strong> },
              { label: 'Location', render: (site) => text(site.location) || '—' },
              {
                label: 'Warehouses',
                render: (site) => {
                  const members = catalog.data.warehouses.filter((w) => w.siteId === site.id);
                  return members.length ? (
                    <ul className="site-member-list">
                      {members.map((w) => (
                        <li key={w.id}>
                          {w.name}
                          {!w.active && <small>Inactive</small>}
                        </li>
                      ))}
                    </ul>
                  ) : (
                    <span className="muted">No warehouses</span>
                  );
                },
              },
              {
                label: '',
                render: (site) => (
                  <button
                    className="button secondary small"
                    aria-label={`Edit site ${text(site.name)}`}
                    disabled={readOnly}
                    title={readOnly ? READ_ONLY_HINT : undefined}
                    onClick={() =>
                      openForm({
                        title: 'Edit site',
                        submit: 'Save site',
                        fields: [
                          { name: 'name', label: 'Site name', defaultValue: text(site.name) },
                          { name: 'location', label: 'Location', defaultValue: text(site.location) },
                        ],
                        run: async (values, key) => {
                          await request(
                            `${siteAccessPath}/sites/${encodeURIComponent(site.id)}`,
                            values,
                            key,
                          );
                          await invalidate();
                        },
                      })
                    }
                  >
                    <Pencil size={13} /> Edit site
                  </button>
                ),
              },
            ]}
          />
        ) : (
          <Empty title="No sites" body="Sites will appear here when they are configured for this company." />
        )}
      </QueryState>
    </Panel>
  );
}
