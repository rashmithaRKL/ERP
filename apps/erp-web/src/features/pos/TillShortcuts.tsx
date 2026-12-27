import { Overlay } from '../../components';
import { useLocale } from '../i18n/LocaleProvider';
import type { ShopText } from '../i18n/shop/keys';

/**
 * The till's keyboard shortcuts (Bakery POS Phase 2), in the order the help lists them. Function keys work anywhere on
 * the sale screen while no dialog is open; the documented list is in `docs/workflows/RETAIL_POS.md`.
 */
export const TILL_SHORTCUTS: { keys: string[]; action: ShopText }[] = [
  { keys: ['F2'], action: 'Search or scan: puts the cursor in the search field' },
  {
    keys: ['↑', '↓', 'Enter'],
    action: 'Choose a search result and add it (Enter with none chosen looks the code up)',
  },
  { keys: ['6', '*'], action: 'Quantity for the next scan or tap: type 6* then scan, or 6*code and Enter' },
  { keys: ['F3'], action: 'Change the quantity of the last line (Enter to confirm)' },
  { keys: ['F7'], action: 'Sale discount' },
  { keys: ['F9'], action: 'Choose the customer' },
  { keys: ['F8'], action: 'Park the sale, or open parked bills when the cart is empty' },
  { keys: ['F4'], action: 'Review and pay' },
  { keys: ['Esc'], action: 'Clear the search, or close the open window' },
  { keys: ['F1'], action: 'This list' },
];

export function ShortcutHelp({ onClose }: { onClose: () => void }) {
  const { t } = useLocale();
  return (
    <Overlay
      title={t('Keyboard shortcuts')}
      subtitle={t('A barcode scanner works anywhere on the sale screen')}
      onClose={onClose}
      focusFirstField={false}
    >
      <dl className="pos-till-keys">
        {TILL_SHORTCUTS.map((shortcut) => (
          <div key={shortcut.action} style={{ display: 'contents' }}>
            <dt>
              {shortcut.keys.map((key, i) => (
                <span key={key}>
                  {i > 0 && ' '}
                  <kbd>{key}</kbd>
                </span>
              ))}
            </dt>
            <dd>{t(shortcut.action)}</dd>
          </div>
        ))}
      </dl>
      <div className="dialog-footer">
        <button type="button" className="button primary" onClick={onClose}>
          {t('Done')}
        </button>
      </div>
    </Overlay>
  );
}
