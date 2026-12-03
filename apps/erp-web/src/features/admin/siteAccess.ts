import { useQuery } from '@tanstack/react-query';
import { request } from '../../lib/api';
import { ADMIN } from './api';

type Site = { id: string; name: string; location: string | null };
type Warehouse = { id: string; siteId: string; name: string; active: boolean };
export type SiteCatalog = { sites: Site[]; warehouses: Warehouse[] };
export type UserSiteAccess = { restricted: boolean; siteIds: string[]; warehouseIds: string[] };

export const siteAccessPath = '/admin/site-access';
export const userSiteAccessPath = (id: string) => `${siteAccessPath}/users/${encodeURIComponent(id)}`;
export const userSiteAccessKey = (id: string) => [ADMIN, 'site-access', 'user', id];

export function useSiteCatalog() {
  return useQuery({
    queryKey: [ADMIN, 'site-access'],
    queryFn: () => request<SiteCatalog>(siteAccessPath),
  });
}
