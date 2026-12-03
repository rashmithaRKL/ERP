import { useQuery, useQueryClient } from '@tanstack/react-query';
import { request } from '../../lib/api';
import type { LicenceSummary, Row } from '../../lib/api';
import { ADMIN } from '../admin/api';

/** `GET /licence` (ADMIN): the Licence section of Administration. Never contains the signature or the document. */
export type LicenceDetail = LicenceSummary & {
  licence: null | {
    licenceId: string;
    licensee: string;
    tenantId: string | null;
    siteId: string;
    siteName: string | null;
    installationId: string | null;
    edition: string;
    features: string[];
    maxActiveUsers: number;
    issuedAt: string;
    validFrom: string;
    expiresAt: string;
    graceDays: number;
    onlineCheck: boolean;
    keyId: string;
    source: 'UPLOAD' | 'ONLINE';
    installedAt: string;
    installedBy: string;
  };
  problem: null | { code: string; message: string };
  revocationReason: string | null;
  users: { active: number; max: number | null; enforced: boolean };
  clock: { systemTime: string; trustedTime: string; behind: boolean; behindMinutes: number };
  online: {
    configured: boolean;
    enabled: boolean;
    lastCheckAt: string | null;
    lastResult: 'OK' | 'RENEWED' | 'REVOKED' | 'UNREACHABLE' | 'REJECTED' | null;
    lastMessage: string | null;
    nextCheckAt: string | null;
    failures: number;
  };
  installation: {
    installationId: string;
    tenantId: string;
    company: string;
    sites: Row[];
    activeUsers: number;
    devKeysTrusted: boolean;
    vendorKeys: number;
  };
  history: Row[];
};

export const LICENCE = 'licence';

/** The same detail under the administration query prefix, so user changes (which invalidate it) refresh the usage. */
export function useLicenceUsage() {
  return useQuery({ queryKey: [ADMIN, LICENCE], queryFn: () => request<LicenceDetail>('/licence') });
}

export function useLicence(enabled = true) {
  return useQuery({ queryKey: [LICENCE], queryFn: () => request<LicenceDetail>('/licence'), enabled });
}

/** Refreshes the licence detail and the shared `/api/state` (banner, read-only state). */
export function useLicenceRefresh() {
  const qc = useQueryClient();
  return () =>
    Promise.all([
      qc.invalidateQueries({ queryKey: [LICENCE] }),
      qc.invalidateQueries({ queryKey: [ADMIN, LICENCE] }),
      qc.invalidateQueries({ queryKey: ['state'] }),
    ]);
}

export type InstallResult = {
  licenceId: string;
  licensee: string;
  expiresAt: string;
  maxActiveUsers: number;
  state: string;
  replaced?: boolean;
  alreadyInstalled?: boolean;
};

export const installLicence = (fileName: string, content: string, key: string) =>
  request<InstallResult>('/licence', { fileName, content }, key);

export const requestOnlineCheck = () => request<{ queued: boolean }>('/licence/online-check', {});

/** The JSON a customer sends to DexLanka to request a licence for this installation. */
export function licenceRequest(detail: LicenceDetail) {
  const i = detail.installation;
  return {
    type: 'DEXLANKA_LICENCE_REQUEST',
    company: i.company,
    tenantId: i.tenantId,
    sites: i.sites.map((s) => ({ id: s.id, name: s.name, location: s.location })),
    installationId: i.installationId,
    activeUsers: i.activeUsers,
    currentLicenceId: detail.licence?.licenceId ?? null,
  };
}
