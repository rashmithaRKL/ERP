import { useNavigate } from 'react-router-dom';
import { ArrowUpRight, Info, Lock, TriangleAlert } from 'lucide-react';
import type { LicenceSummary } from '../../lib/api';
import { licenceBanner } from './licence';

/**
 * Header banner (V36) from the `licence` state key: read-only mode and the grace period for everyone; the expiry
 * warning (30 days), evaluation and clock problems for administrators, who get a link to Administration → Licence.
 */
export function LicenceBanner({ licence, role }: { licence?: LicenceSummary; role: string }) {
  const navigate = useNavigate();
  const banner = licenceBanner(licence, role);
  if (!banner) return null;
  const Icon = banner.tone === 'red' ? Lock : banner.tone === 'blue' ? Info : TriangleAlert;
  return (
    <div className={`licence-banner ${banner.tone}`} role={banner.tone === 'red' ? 'alert' : 'status'}>
      <Icon size={17} aria-hidden="true" />
      <p>
        <strong>{banner.title}.</strong> {banner.message}
      </p>
      {banner.manage && (
        <button className="licence-banner-link" onClick={() => navigate('/settings?tab=licence')}>
          Manage licence
          <ArrowUpRight size={13} />
        </button>
      )}
    </div>
  );
}
