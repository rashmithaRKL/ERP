import { useId } from 'react';
import { useInfiniteQuery } from '@tanstack/react-query';
import { ArrowRight, Radio } from 'lucide-react';
import { Link } from 'react-router-dom';
import { useWorkspace } from '../../app/workspace';
import { request } from '../../lib/api';
import type { Row, Value } from '../../lib/api';
import { text } from '../../lib/format';
import { LoadMore, QueryState } from '../inventory/shared';
import { machineObservationsPath, observationState, telemetryAdminLink, utcTime } from './history';
import './telemetry.css';

type Page = { items: Row[]; next: string };

function UtcTime({ value }: { value: Value }) {
  const label = utcTime(value);
  if (!label) return <>{text(value) || '—'}</>;
  return (
    <time dateTime={text(value)} title={text(value)}>
      {label} UTC
    </time>
  );
}

/**
 * V34: a work center's imported telemetry observations in its drawer, newest imports first. Every role that sees the
 * Work centers page reads them; administrators also get a link to the filtered Administration → Telemetry tab.
 */
export function MachineTelemetry({ machineId }: { machineId: string }) {
  const { can, user } = useWorkspace();
  const headingId = useId();
  const history = useInfiniteQuery({
    // Under the Telemetry tab's key, so a completed import refreshes this history too.
    queryKey: ['telemetry', `${user.tenant.id}/${user.id}`, 'observations', 'machine', machineId],
    queryFn: ({ pageParam }) => request<Page>(machineObservationsPath(machineId, pageParam)),
    initialPageParam: '',
    getNextPageParam: (page) => page.next || undefined,
  });
  const rows = history.data?.pages.flatMap((page) => page.items) ?? [];

  return (
    <section className="telemetry-machine" aria-labelledby={headingId}>
      <h3 className="mnt-section" id={headingId}>
        <Radio size={15} aria-hidden="true" /> Telemetry observations
        <small>Newest imports first</small>
      </h3>
      <QueryState
        pending={history.isPending}
        error={rows.length ? null : history.error}
        retry={() => void history.refetch()}
      >
        {rows.length ? (
          <>
            <ol className="mnt-history" aria-labelledby={headingId}>
              {rows.map((r) => {
                const state = observationState(r.state);
                return (
                  <li key={r.id}>
                    <span className={`mnt-history-icon telemetry-state ${state.tone}`} aria-hidden="true">
                      <Radio size={14} />
                    </span>
                    <div>
                      <strong>
                        Observed <UtcTime value={r.observedAt} />
                      </strong>
                      <p>
                        Event {text(r.eventId)} · source {text(r.source)}
                      </p>
                      <small>
                        Imported <UtcTime value={r.receivedAt} />
                      </small>
                    </div>
                    <span className={`badge ${state.tone}`}>
                      <i />
                      {state.label}
                    </span>
                  </li>
                );
              })}
            </ol>
            {history.isFetchNextPageError && (
              <div className="form-error" role="alert">
                {history.error?.message}
              </div>
            )}
            <LoadMore query={history} count={rows.length} />
          </>
        ) : (
          <p className="muted inv-small">No telemetry observations imported for this work center yet.</p>
        )}
      </QueryState>
      {can() && (
        <Link className="button secondary small telemetry-machine-link" to={telemetryAdminLink(machineId)}>
          Manage telemetry imports
          <ArrowRight size={14} aria-hidden="true" />
        </Link>
      )}
    </section>
  );
}
