import { Link } from 'react-router-dom';
import { ArrowUpRight, BookOpen } from 'lucide-react';
import { Overlay } from '../../../components';
import { date, text } from '../../../lib/format';
import {
  basisLabel,
  figure,
  referenceEntry,
  referencePage,
  referenceTypeLabel,
  scopeLabel,
  sideLabels,
  signedFigure,
} from './api';
import type { ReconLine } from './api';
import { ReconStatus } from './ReconStatus';

/** MB-27f: one check of the daily reconciliation and the documents behind its difference. */
export function ReconciliationDrawer({
  line,
  day,
  onClose,
  onOpenEntry,
}: {
  line: ReconLine;
  day: string;
  onClose: () => void;
  onOpenEntry: (id: string) => void;
}) {
  const sides = sideLabels(line);
  const shown = line.references.length;
  const scope = scopeLabel(line.scope);
  return (
    <Overlay
      drawer
      title={line.title}
      subtitle={[scope, date(day)].filter(Boolean).join(' · ')}
      onClose={onClose}
      focusFirstField={false}
    >
      <div className="drawer-body recon-drawer">
        <div className="recon-drawer-status">
          <ReconStatus flagged={line.flagged} />
          <span className="muted">{basisLabel(line.basis)}</span>
        </div>
        <dl className="recon-figures" aria-label="Check figures">
          <div>
            <dt>{sides.source}</dt>
            <dd className="acc-amount">{figure(line, line.source)}</dd>
          </div>
          <div>
            <dt>{sides.ledger}</dt>
            <dd className="acc-amount">{figure(line, line.ledger)}</dd>
          </div>
          <div className={line.flagged ? 'recon-off' : undefined}>
            <dt>Difference</dt>
            <dd className="acc-amount">{signedFigure(line, line.difference)}</dd>
          </div>
        </dl>
        {line.detail && <p className="recon-detail">{line.detail}</p>}
        {line.components && line.components.length > 0 && (
          <dl className="recon-components" aria-label={`Parts of the ${sides.source.toLowerCase()} figure`}>
            {line.components.map((part) => (
              <div key={part.label}>
                <dt>{part.label}</dt>
                <dd className="acc-amount">{figure(line, part.amount)}</dd>
              </div>
            ))}
          </dl>
        )}
        {line.accounts.length > 0 && (
          <p className="recon-accounts">
            <span>Control accounts</span>
            {line.accounts.map((account) => (
              <code key={account}>{account}</code>
            ))}
          </p>
        )}
        <section className="recon-references" aria-labelledby={`recon-refs-${line.code}`}>
          <h3 id={`recon-refs-${line.code}`}>
            {line.flagged || line.reference_count ? 'Documents to review' : 'Documents'}
          </h3>
          {shown === 0 ? (
            <p className="muted">
              {line.flagged
                ? 'This check names no single document. Compare the totals on the linked page.'
                : 'Nothing to review: the two sides agree.'}
            </p>
          ) : (
            <>
              {line.reference_count > shown && (
                <p className="muted" role="note">
                  {`Showing the first ${shown} of ${line.reference_count} documents. Export the CSV or open the page for the rest.`}
                </p>
              )}
              <ul>
                {line.references.map((reference, index) => {
                  const page = referencePage(reference, line);
                  const entry = referenceEntry(reference);
                  const number = text(reference.number) || 'No number';
                  return (
                    <li
                      key={`${reference.type}-${number}-${reference.document_id ?? reference.entry_id ?? index}`}
                    >
                      <div className="cell-stack">
                        <strong>{number}</strong>
                        <span>
                          {[referenceTypeLabel(reference.type), reference.date ? date(reference.date) : '']
                            .filter(Boolean)
                            .join(' · ')}
                        </span>
                      </div>
                      <div className="recon-ref-actions">
                        {entry && (
                          <button
                            type="button"
                            className="button secondary small"
                            onClick={() => onOpenEntry(entry)}
                            aria-label={`Open the journal entry of ${number}`}
                          >
                            <BookOpen size={13} />
                            Entry
                          </button>
                        )}
                        {page && (
                          <Link
                            className="button secondary small"
                            to={page}
                            aria-label={`Open the page for ${number}`}
                          >
                            <ArrowUpRight size={13} />
                            Page
                          </Link>
                        )}
                      </div>
                    </li>
                  );
                })}
              </ul>
            </>
          )}
        </section>
        {line.link && (
          <Link className="button secondary recon-page-link" to={line.link.path}>
            <ArrowUpRight size={15} />
            {line.link.label}
          </Link>
        )}
      </div>
    </Overlay>
  );
}
