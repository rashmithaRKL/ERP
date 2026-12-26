/** V131 the customer's pages, outside any session: kept small, the app shell checks them before anything loads. */
export const ORDER_PATH = '/order';
export const STATUS_PATH = '/cake-order';

/** A share-link or status token from a URL fragment (`#<token>`), or null. */
export function parseToken(hash: string): string | null {
  const token = hash.replace(/^#/, '').trim();
  return /^[A-Za-z0-9_-]{40,64}$/.test(token) ? token : null;
}

/** The shop slug of `/order/<slug>`, or null (the share link is `/order#<token>`). */
export function parseSlug(pathname: string): string | null {
  const match = /^\/order\/([a-z0-9][a-z0-9-]{1,38}[a-z0-9])\/?$/.exec(pathname);
  return match ? match[1] : null;
}

export const isStatusPath = (pathname: string) => pathname === STATUS_PATH || pathname === `${STATUS_PATH}/`;

/** True for `/order/<slug>`, `/order` (the share link) and `/cake-order` (the status page). */
export function isCakePortalPath(pathname: string) {
  return (
    pathname === ORDER_PATH ||
    pathname === `${ORDER_PATH}/` ||
    isStatusPath(pathname) ||
    parseSlug(pathname) !== null
  );
}
