import { useState } from 'react';
import type { MouseEvent } from 'react';
import { ChevronRight, CircleHelp, Ellipsis, Moon, Search, Settings2, Sun } from 'lucide-react';
import type { LucideIcon } from 'lucide-react';
import { motion } from 'motion/react';
import { NavLink, useNavigate } from 'react-router-dom';
import { Overlay } from '../components';
import { useLocale } from '../features/i18n/LocaleProvider';
import { canTransitionViews, navigateWithTransition, usePlatform } from './platform';
import { navGroups } from './routes';
import type { PageRoute } from './routes';

/** The iOS selection lens glides between tabs with a little give, like the system tab bar. */
const lensSpring = { type: 'spring', stiffness: 520, damping: 34, mass: 0.9 } as const;

type Destination = { label: string; icon: LucideIcon; active: boolean } & (
  { to: string } | { onPress: () => void; expanded?: boolean }
);

export function AdaptiveNavigation({ items, label }: { items: Destination[]; label: string }) {
  const navigate = useNavigate();
  const { native, platform } = usePlatform();
  const lens = native && platform === 'ios';
  /** In a native style a tab change runs as a view transition where the browser has them. */
  function transition(event: MouseEvent<HTMLAnchorElement>, to: string, active: boolean) {
    if (active || event.defaultPrevented || event.button !== 0) return;
    if (event.metaKey || event.altKey || event.ctrlKey || event.shiftKey || !canTransitionViews()) return;
    event.preventDefault();
    navigateWithTransition(() => navigate(to));
  }
  return (
    <nav className="adaptive-nav" aria-label={label}>
      {items.map((item) => {
        const Icon = item.icon;
        const contents = (
          <>
            {lens && item.active && (
              <motion.span
                className="adaptive-nav-lens"
                layoutId="adaptive-nav-lens"
                transition={lensSpring}
              />
            )}
            <span className="adaptive-nav-icon">
              <Icon size={20} aria-hidden />
            </span>
            <span className="adaptive-nav-label">{item.label}</span>
          </>
        );
        return 'to' in item ? (
          <NavLink
            key={item.to}
            to={item.to}
            end
            className="adaptive-nav-item"
            data-active={item.active || undefined}
            onClick={(event) => transition(event, item.to, item.active)}
          >
            {contents}
          </NavLink>
        ) : (
          <button
            key={item.label}
            className="adaptive-nav-item"
            type="button"
            data-active={item.active || undefined}
            aria-current={item.expanded === undefined && item.active ? 'page' : undefined}
            aria-expanded={item.expanded}
            aria-haspopup={item.expanded === undefined ? undefined : 'dialog'}
            onClick={item.onPress}
          >
            {contents}
          </button>
        );
      })}
    </nav>
  );
}

export const MoreIcon = Ellipsis;

export function WorkspaceNavigationMenu({
  routes,
  favorites,
  dark,
  onToggleTheme,
  onHelp,
  onClose,
}: {
  routes: PageRoute[];
  favorites: string[];
  dark: boolean;
  onToggleTheme: () => void;
  onHelp: () => void;
  onClose: () => void;
}) {
  const { t } = useLocale();
  const [query, setQuery] = useState('');
  const search = query.trim().toLocaleLowerCase();
  const matches = routes.filter(({ label, description }) =>
    [label, t(label), description].some((text) => text?.toLocaleLowerCase().includes(search)),
  );
  const groups = [
    {
      key: 'nav.favorites' as const,
      items: search ? [] : matches.filter(({ path }) => favorites.includes(path)),
    },
    ...navGroups.map((group) => ({
      key: `nav.${group}` as const,
      items: matches.filter((item) => item.group === group),
    })),
  ];
  return (
    <Overlay
      title={t('shell.allPages')}
      className="adaptive-navigation-dialog"
      focusFirstField={false}
      onClose={onClose}
    >
      <div className="adaptive-navigation-search">
        <Search size={19} aria-hidden />
        <input
          aria-label={t('shell.searchPages')}
          placeholder={t('shell.searchPages')}
          value={query}
          onChange={(event) => setQuery(event.target.value)}
        />
      </div>
      <nav className="adaptive-directory" aria-label={t('shell.mainNavigation')}>
        {groups.map(
          ({ key, items }) =>
            items.length > 0 && (
              <section key={key}>
                <h3>{t(key)}</h3>
                <ul>
                  {items.map((item) => (
                    <li key={item.path}>
                      <NavLink to={item.path} end onClick={onClose}>
                        <item.icon size={19} aria-hidden />
                        <span>{t(item.label)}</span>
                        <ChevronRight size={16} aria-hidden />
                      </NavLink>
                    </li>
                  ))}
                </ul>
              </section>
            ),
        )}
        {search &&
          matches.length === 0 &&
          !t('shell.administration').toLocaleLowerCase().includes(search) && (
            <p className="adaptive-directory-empty" role="status">
              {t('shell.noMatchingPages')}
            </p>
          )}
        {(!search || t('shell.administration').toLocaleLowerCase().includes(search)) && (
          <NavLink to="/settings" end onClick={onClose} className="adaptive-directory-setting">
            <Settings2 size={19} aria-hidden />
            <span>{t('shell.administration')}</span>
            <ChevronRight size={16} aria-hidden />
          </NavLink>
        )}
      </nav>
      <div className="adaptive-navigation-tools">
        <button type="button" className="button secondary" onClick={onToggleTheme}>
          {dark ? <Sun size={17} aria-hidden /> : <Moon size={17} aria-hidden />}
          {t(dark ? 'shell.useLightTheme' : 'shell.useDarkTheme')}
        </button>
        <button type="button" className="button secondary" onClick={onHelp}>
          <CircleHelp size={17} aria-hidden />
          {t('shell.helpResources')}
        </button>
      </div>
    </Overlay>
  );
}
