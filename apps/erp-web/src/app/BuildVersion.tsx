import { useQuery } from '@tanstack/react-query';
import { request } from '../lib/api';

/**
 * MB-14a: `GET /api/version` (signed in). Only administrators and platform operators get the commit and build time;
 * every other role, and everyone in the hosted demo, gets the version alone.
 */
export type BuildInfo = { version: string; commit?: string; buildTime?: string | null };

/** "Version 0.1.0 · build 1a2b3c4d5e6f · 22 Dec 2026" for the profile dialog; nothing until the server answers. */
export function buildLabel(info: BuildInfo) {
  const parts = [`Version ${info.version}`];
  if (info.commit && info.commit !== 'unknown') parts.push(`build ${info.commit}`);
  const built = info.buildTime ? new Date(info.buildTime) : null;
  if (built && !Number.isNaN(built.getTime()))
    parts.push(built.toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric' }));
  return parts.join(' · ');
}

/** The running server build, quoted when reporting a problem. */
export function BuildVersion() {
  const build = useQuery({
    queryKey: ['build-version'],
    queryFn: () => request<BuildInfo>('/version'),
    staleTime: Infinity,
    retry: false,
  });
  if (!build.data) return null;
  return (
    <p className="muted profile-version" aria-label="Server build">
      DexLanka Manufacturing Pro · {buildLabel(build.data)}
    </p>
  );
}
