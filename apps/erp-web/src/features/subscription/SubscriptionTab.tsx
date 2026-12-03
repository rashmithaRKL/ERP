import { useWorkspace } from '../../app/workspace';
import { Badge, Empty, Panel } from '../../components';
import { fmt } from '../../lib/format';
import { useLocale } from '../i18n/LocaleProvider';
import { formatLocaleDate } from '../i18n/locale';
import { moduleLabel } from './modules';
import { seatsLabel } from './subscription';

export function SubscriptionTab() {
  const { can, data, user } = useWorkspace();
  const { locale } = useLocale();
  const subscription = data?.subscription ?? user.entitlements;
  if (!can()) return null;
  return (
    <Panel
      title="Workspace subscription"
      action={subscription?.readOnly ? <Badge value="READ_ONLY" /> : undefined}
    >
      {subscription ? (
        <div className="licence-body">
          <div className="licence-figures">
            <div>
              <span>Plan</span>
              <strong>{subscription.plan.name}</strong>
            </div>
            <div>
              <span>Seats</span>
              <strong>{seatsLabel(subscription.seatsUsed, subscription.seatLimit)}</strong>
            </div>
            <div>
              <span>Trial ends</span>
              <strong>
                {subscription.trialEndsOn ? formatLocaleDate(locale, subscription.trialEndsOn) : 'No trial'}
              </strong>
              {!subscription.readOnly && subscription.trialDaysLeft !== null && (
                <small>
                  {fmt(subscription.trialDaysLeft)} {subscription.trialDaysLeft === 1 ? 'day' : 'days'} left
                </small>
              )}
            </div>
          </div>
          <section aria-label="Included modules">
            <h3>Included modules</h3>
            <ul className="subscription-modules">
              {subscription.modules.map((module) => (
                <li key={module}>
                  <span className="chip">{moduleLabel(module)}</span>
                </li>
              ))}
            </ul>
          </section>
        </div>
      ) : (
        <Empty
          title="Subscription details unavailable"
          body="Subscription details will appear when the server provides them."
        />
      )}
    </Panel>
  );
}
