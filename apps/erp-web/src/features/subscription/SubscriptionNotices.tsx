import { ArrowUpRight, Lock } from 'lucide-react';
import { Link } from 'react-router-dom';
import { useWorkspace } from '../../app/workspace';
import { Empty } from '../../components';
import { moduleLabel } from './modules';
import { trialEndedMessage } from './subscription';

export function NotIncluded({ module }: { module?: string }) {
  return (
    <Empty
      title="Not included in your plan"
      body={
        module
          ? `Contact your service provider to add ${moduleLabel(module)} to your plan.`
          : 'Contact your service provider to change your plan.'
      }
    />
  );
}

export function TrialBanner() {
  const { user } = useWorkspace();
  const entitlement = user.entitlements;
  if (!entitlement?.readOnly) return null;
  return (
    <div className="licence-banner red" role="alert">
      <Lock size={17} aria-hidden="true" />
      <p>
        <strong>Workspace is read-only.</strong> {trialEndedMessage(entitlement.trialEndsOn)}
      </p>
      {user.role === 'ADMIN' && (
        <Link className="licence-banner-link" to="/settings?tab=subscription">
          View subscription
          <ArrowUpRight size={13} aria-hidden="true" />
        </Link>
      )}
    </div>
  );
}
