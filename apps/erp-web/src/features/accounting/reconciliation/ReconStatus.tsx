/** Balanced or difference, readable as text (not colour alone). */
export function ReconStatus({ flagged }: { flagged: boolean }) {
  return (
    <span className={`badge ${flagged ? 'red' : 'green'}`}>
      <i />
      {flagged ? 'difference' : 'balanced'}
    </span>
  );
}
