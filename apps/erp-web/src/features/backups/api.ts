import { useQuery } from '@tanstack/react-query';
import { request } from '../../lib/api';
import type { BackupsOverview } from './backupStatus';

/** V35: `GET /api/admin/backups` (administrators only), refreshed every minute while the section is open. */
export function useBackups() {
  return useQuery({
    queryKey: ['admin', 'backups'],
    queryFn: () => request<BackupsOverview>('/admin/backups'),
    refetchInterval: 60_000,
  });
}
