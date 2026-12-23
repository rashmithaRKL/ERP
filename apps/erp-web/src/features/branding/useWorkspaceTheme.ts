import { useEffect, useState } from 'react';
import type { Session } from '../../lib/api';
import { storageOwner } from '../../lib/browserStorage';
import { applyTheme, cachedTheme, cacheTheme, sanitizeTheme } from './themeTokens';

/** `?theme=default` in the address shows the default look for this page load, ignoring the theme and its cache. */
export function safeMode(search: string) {
  return new URLSearchParams(search).get('theme') === 'default';
}

/**
 * V110: applies the signed-in workspace's theme tokens to <html> in the current light or dark mode. While the session
 * is being looked up (a reload) the theme cached for the signed-in account applies; signed out (the sign-in page) and
 * the operator console stay on the defaults, and MB-1f removes the cache with the session. Removing or changing the
 * theme removes exactly the properties it had set.
 */
export function useWorkspaceTheme(user: Session | null | undefined, dark: boolean) {
  const [safe] = useState(() => typeof location !== 'undefined' && safeMode(location.search));
  const operator = user?.kind === 'OPERATOR';
  const workspace = !!user && !operator;
  const theme = JSON.stringify(
    safe || operator || user === null ? {} : user === undefined ? cachedTheme() : sanitizeTheme(user.theme),
  );
  const owner = storageOwner(user);
  const tenantId = owner?.tenantId;
  const userId = owner?.userId;
  useEffect(() => {
    if (safe) return;
    if (operator) cacheTheme({});
    else if (workspace && tenantId && userId) cacheTheme(JSON.parse(theme), { tenantId, userId });
  }, [safe, operator, workspace, theme, tenantId, userId]);
  useEffect(
    () => applyTheme(document.documentElement, JSON.parse(theme), dark ? 'dark' : 'light'),
    [theme, dark],
  );
}
