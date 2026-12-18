import { snapshotNotes } from './snapshot';
import type { DocumentSnapshot } from './snapshot';

/** The V100 snapshot notes of a posted document's view (nothing for a draft or an unchanged posted snapshot). */
export function SnapshotNote({
  snapshot,
  party,
}: {
  snapshot: DocumentSnapshot | null | undefined;
  party: string;
}) {
  const notes = snapshotNotes(snapshot, party);
  if (!notes.length) return null;
  return (
    <div className="doc-snapshot-note" role="note">
      {notes.map((note) => (
        <p key={note}>{note}</p>
      ))}
    </div>
  );
}
