import type { ReactNode } from 'react';
import { Info } from 'lucide-react';
import { useOptionalWorkspace } from '../app/workspace';
import './TruncatedNotice.css';

/** Displays a view-specific explanation when any of its workspace lists is incomplete. */
export function TruncatedNotice({ sections, children }: { sections: string[]; children: ReactNode }) {
  const truncated = useOptionalWorkspace()?.data?.truncated;
  if (!sections.some((section) => truncated?.[section])) return null;
  return (
    <p className="truncated-notice" role="note">
      <Info size={14} aria-hidden="true" />
      <span>{children}</span>
    </p>
  );
}
