import { PackageOpen } from 'lucide-react';
import { useLocale } from '../features/i18n/LocaleProvider';

export function Empty({ title, body }: { title?: string; body?: string }) {
  const { t } = useLocale();
  title ??= t('Nothing here yet');
  body ??= t('New records will appear here as your team gets to work.');
  return (
    <div className="empty">
      <PackageOpen size={32} strokeWidth={1.4} />
      <strong>{title}</strong>
      <p>{body}</p>
    </div>
  );
}
