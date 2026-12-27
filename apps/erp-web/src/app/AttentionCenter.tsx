import { useNavigate } from 'react-router-dom';
import { Bell, ChevronRight } from 'lucide-react';
import { Empty, Overlay } from '../components';
import { useAttention } from '../features/attention/useAttention';
import { fmt } from '../lib/format';
import { useLocale } from '../features/i18n/LocaleProvider';

/**
 * Bell-icon notifications: every group of the shared attention model (`features/attention`), with up to five records
 * each and a "more" link, in the same order and with the same counts as the overview's "Needs your attention" panel.
 */
export function AttentionCenter({ onClose }: { onClose: () => void }) {
  const { t } = useLocale();
  const navigate = useNavigate();
  const { groups, total, caughtUp } = useAttention();
  return (
    <Overlay
      title={t('Attention center')}
      subtitle={
        caughtUp
          ? t('Exceptions from current manufacturing records')
          : total === 1
            ? t('1 record needs attention')
            : t('{count} records need attention', { count: fmt(total) })
      }
      onClose={onClose}
    >
      <div className="notification-list">
        {groups.flatMap((group) =>
          group.items.map((item) => (
            <button
              key={item.key}
              onClick={() => {
                navigate(item.path);
                onClose();
              }}
            >
              <span className={`attention-symbol ${group.tone}`}>
                <group.icon size={17} />
              </span>
              <span>
                <strong>{item.title}</strong>
                {item.body && <small>{item.body}</small>}
              </span>
              <ChevronRight size={15} />
            </button>
          )),
        )}
        {caughtUp && <Empty title={t('You’re all caught up')} />}
      </div>
    </Overlay>
  );
}

/** Header bell: the dot and label follow the same attention model as the attention center. */
export function NotificationButton({ onOpen }: { onOpen: () => void }) {
  const { t } = useLocale();
  const { total, caughtUp } = useAttention();
  return (
    <button
      className={`icon-button notification-button ${caughtUp ? '' : 'has-notification'}`}
      aria-label={
        caughtUp
          ? t('Open notifications')
          : t('Open notifications ({count} need attention)', { count: fmt(total) })
      }
      onClick={onOpen}
    >
      <Bell size={19} />
    </button>
  );
}
