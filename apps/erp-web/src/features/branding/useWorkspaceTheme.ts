import { useEffect } from 'react';
import type { Session } from '../../lib/api';
import { applyTheme, cachedTheme, cacheTheme, sanitizeTheme } from './themeTokens';

/**
 * V110: applies the signed-in workspace's theme tokens to <html> in the current light or dark mode. Before a session
 * exists (sign-in page, first load) the theme last cached in this browser applies; the operator console stays on the
 * defaults. Removing or changing the theme removes exactly the properties it had set.
 */
export function useWorkspaceTheme(user: Session | null | undefined, dark: boolean) {
  const workspace = user && user.kind !== 'OPERATOR';
  const theme = JSON.stringify(user == null ? cachedTheme() : workspace ? sanitizeTheme(user.theme) : {});
  useEffect(() => {
    if (workspace) cacheTheme(JSON.parse(theme));
  }, [workspace, theme]);
  useEffect(
    () => applyTheme(document.documentElement, JSON.parse(theme), dark ? 'dark' : 'light'),
    [theme, dark],
  );
}
