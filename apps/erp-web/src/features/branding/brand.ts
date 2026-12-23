import { useEffect } from 'react';
import { Building2, Factory } from 'lucide-react';
import type { Session, User } from '../../lib/api';
import { text } from '../../lib/format';
import { hasModule } from '../subscription/modules';
import { accentForeground } from './branding';

/**
 * MB-3b: the one place that names the platform vendor. A workspace with its own branding (a logo, an accent colour or
 * theme tokens) is shown under its own name and mark everywhere its people look: browser tab, favicon, navigation,
 * sign-in steps that have a session, footer. Without its own branding, and before anyone signs in, the platform
 * default below applies. The vendor stays named on platform surfaces (the super-admin console, licences) and in the
 * removable "Powered by" line (owner decision D5).
 */
export const PLATFORM_NAME = 'DexLanka';
export const PLATFORM_PRODUCT = 'DexLanka Manufacturing Pro';
export const POWERED_BY = `Powered by ${PLATFORM_NAME}`;

export type Brand = {
  /** What the product is called: the workspace's name when it has its own branding. */
  product: string;
  /** The browser tab title. */
  title: string;
  /** An image URL: the workspace logo, its monogram, or the platform mark. */
  mark: string;
  /** The workspace has its own branding, so the vendor's name and marketing lines give way to it. */
  workspace: boolean;
};

export const PLATFORM_MARK = '/favicon.svg';

export const platformBrand: Brand = {
  product: PLATFORM_PRODUCT,
  title: `${PLATFORM_NAME} · Manufacturing Pro`,
  mark: PLATFORM_MARK,
  workspace: false,
};

const HEX = /^#[0-9a-f]{6}$/i;
const NEUTRAL_MARK = '#475467';

function escapeXml(value: string) {
  return value.replace(
    /[<>&'"]/g,
    (c) => ({ '<': '&lt;', '>': '&gt;', '&': '&amp;', "'": '&apos;', '"': '&quot;' })[c] ?? c,
  );
}

/** A square mark with the workspace's first letter on its accent colour, for a workspace without a logo. */
export function monogram(name: string, accent?: string | null) {
  const letter = Array.from(name.trim())[0]?.toLocaleUpperCase() ?? '';
  const fill = accent && HEX.test(accent) ? accent.toLowerCase() : NEUTRAL_MARK;
  const svg =
    `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 40 40"><rect width="40" height="40" rx="10" fill="${fill}"/>` +
    `<text x="20" y="27" text-anchor="middle" font-family="system-ui,sans-serif" font-size="20" font-weight="700" ` +
    `fill="${accentForeground(fill)}">${escapeXml(letter)}</text></svg>`;
  return `data:image/svg+xml,${encodeURIComponent(svg)}`;
}

/** The brand a session shows. Operators and signed-out visitors get the platform default. */
export function brandOf(user: Session | null | undefined): Brand {
  if (!user || user.kind === 'OPERATOR') return platformBrand;
  const logo = user.branding?.logo || null;
  const accent = user.branding?.accentColor || null;
  const own = !!(logo || accent || Object.keys(user.theme ?? {}).length);
  const name = text(user.tenant?.name).trim();
  if (!own || !name) return platformBrand;
  return { product: name, title: name, mark: logo || monogram(name, accent), workspace: true };
}

/**
 * A workspace with the Manufacturing module is a factory; any other (retail, bakery, trading) gets neutral wording and
 * a building icon instead of the factory.
 */
export function makesProducts(user: User) {
  return hasModule(user, 'MANUFACTURING');
}

export function workspaceIcon(user: User) {
  return makesProducts(user) ? Factory : Building2;
}

/** The platform caption under the default mark; workspaces with their own branding show none. */
export function brandCaption(user: User) {
  return makesProducts(user) ? 'MANUFACTURING, CONNECTED.' : 'BUSINESS, CONNECTED.';
}

function iconType(href: string) {
  if (href.startsWith('data:image/png')) return 'image/png';
  if (href.startsWith('data:image/jpeg')) return 'image/jpeg';
  return 'image/svg+xml';
}

/**
 * Sets the browser tab title and favicon to `brand`. `null` (the session is still loading) leaves the neutral title
 * of index.html, so no brand flashes before the workspace is known.
 */
export function useDocumentBrand(brand: Brand | null) {
  const title = brand?.title;
  const mark = brand?.mark;
  useEffect(() => {
    if (title) document.title = title;
  }, [title]);
  useEffect(() => {
    if (!mark) return;
    const icon = document.querySelector<HTMLLinkElement>('link[rel="icon"]');
    if (!icon) return;
    const previous = { href: icon.getAttribute('href'), type: icon.type };
    icon.type = iconType(mark);
    icon.setAttribute('href', mark);
    return () => {
      icon.type = previous.type;
      if (previous.href) icon.setAttribute('href', previous.href);
      else icon.removeAttribute('href');
    };
  }, [mark]);
}
