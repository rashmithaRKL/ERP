import { text } from '../../lib/format';
import { lifecycleLabels, lifecycleTones } from './api';

/** MB-6d item lifecycle status as a badge; `quiet` leaves out ACTIVE (lists show only exceptions). */
export function LifecycleBadge({ status, quiet = false }: { status: unknown; quiet?: boolean }) {
  const value = text(status) || 'ACTIVE';
  if (quiet && value === 'ACTIVE') return null;
  return (
    <span className={`badge ${lifecycleTones[value] || 'gray'}`} title="Lifecycle status">
      <i />
      {lifecycleLabels[value] || value.toLowerCase()}
    </span>
  );
}
