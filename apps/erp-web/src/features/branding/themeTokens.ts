import { readSessionCache, writeSessionCache } from '../../lib/browserStorage';
import type { StorageOwner } from '../../lib/browserStorage';

/**
 * V110 (MB-3a) theme tokens: the web half of `platform.ThemeTokens`. A theme is sparse (only values that differ from
 * the defaults below, which are the values in styles.css) and is applied as inline custom properties on <html>, so a
 * workspace without a theme renders exactly as before. Everything is re-validated here: a value that is not a hex
 * colour, a listed id or an in-range integer is ignored, and fonts are ids mapped to the stacks below, never CSS text.
 */
export const themeColors = [
  'background',
  'surface',
  'soft',
  'border',
  'text',
  'heading',
  'muted',
  'secondary',
  'focus',
  'success',
  'warning',
  'danger',
  'info',
  'sidebar',
  'sidebarText',
] as const;
export type ThemeColor = (typeof themeColors)[number];
export type ThemeMode = 'light' | 'dark';

export const themeFonts = ['DM_SANS', 'MANROPE', 'SYSTEM', 'HUMANIST', 'SERIF'] as const;
export const themeDensities = ['COMPACT', 'COMFORTABLE', 'SPACIOUS'] as const;
export const themeNavigation = ['DARK', 'LIGHT'] as const;
export const themeSignInLayouts = ['SPLIT', 'SPLIT_REVERSED', 'CENTERED'] as const;
export type ThemeFont = (typeof themeFonts)[number];

export type ThemeTokens = {
  colors?: Partial<Record<ThemeMode, Partial<Record<ThemeColor, string>>>>;
  fontBody?: ThemeFont;
  fontHeading?: ThemeFont;
  fontScale?: number;
  radius?: number;
  density?: (typeof themeDensities)[number];
  navigation?: (typeof themeNavigation)[number];
  signInLayout?: (typeof themeSignInLayouts)[number];
};

export const colorVariables: Record<ThemeColor, string> = {
  background: '--bg',
  surface: '--surface',
  soft: '--soft',
  border: '--border',
  text: '--text',
  heading: '--heading',
  muted: '--muted',
  secondary: '--secondary',
  focus: '--focus',
  success: '--tone-green',
  warning: '--tone-amber',
  danger: '--tone-red',
  info: '--tone-blue',
  sidebar: '--nav-bg',
  sidebarText: '--nav-text',
};

export const defaultColors: Record<ThemeMode, Record<ThemeColor, string>> = {
  light: {
    background: '#f5f6f8',
    surface: '#ffffff',
    soft: '#f5f7fa',
    border: '#e9ecf1',
    text: '#243047',
    heading: '#172235',
    muted: '#647186',
    secondary: '#637085',
    focus: '#d72638',
    success: '#2b7a5e',
    warning: '#8a6729',
    danger: '#aa4e58',
    info: '#4f6c96',
    sidebar: '#111b2b',
    sidebarText: '#939eb0',
  },
  dark: {
    background: '#101724',
    surface: '#182233',
    soft: '#1e2a3d',
    border: '#293448',
    text: '#d2dae7',
    heading: '#edf1f8',
    muted: '#8998b0',
    secondary: '#abb8ce',
    focus: '#ff8a91',
    success: '#6db095',
    warning: '#c99b52',
    danger: '#d88a93',
    info: '#8ba3c6',
    sidebar: '#111b2b',
    sidebarText: '#939eb0',
  },
};

export const themeDefaults = {
  fontBody: 'DM_SANS',
  fontHeading: 'MANROPE',
  fontScale: 100,
  radius: 5,
  density: 'COMFORTABLE',
  navigation: 'DARK',
  signInLayout: 'SPLIT',
} as const;

export const fontScaleRange = { min: 90, max: 120 };
export const radiusRange = { min: 0, max: 12 };

export const fontStacks: Record<ThemeFont, string> = {
  DM_SANS: "'DM Sans Variable', -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif",
  MANROPE: "'Manrope Variable', sans-serif",
  SYSTEM: "system-ui, -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif",
  HUMANIST: "'Segoe UI', 'Gill Sans', 'Trebuchet MS', Verdana, sans-serif",
  SERIF: "Georgia, Cambria, 'Times New Roman', serif",
};

const hex = /^#[0-9a-f]{6}$/i;
const record = (value: unknown): value is Record<string, unknown> =>
  typeof value === 'object' && value !== null && !Array.isArray(value);
const pick = <T extends string>(allowed: readonly T[], value: unknown) =>
  allowed.includes(value as T) ? (value as T) : undefined;
const whole = (value: unknown, { min, max }: { min: number; max: number }) =>
  typeof value === 'number' && Number.isInteger(value) && value >= min && value <= max ? value : undefined;

/** Keeps only valid tokens (from /auth/me, the admin form or the sign-in cache). */
export function sanitizeTheme(value: unknown): ThemeTokens {
  if (!record(value)) return {};
  const theme: ThemeTokens = {};
  if (record(value.colors)) {
    const colors: NonNullable<ThemeTokens['colors']> = {};
    for (const mode of ['light', 'dark'] as const) {
      const chosen = value.colors[mode];
      if (!record(chosen)) continue;
      const valid = Object.fromEntries(
        themeColors.flatMap((token) => {
          const color = chosen[token];
          return typeof color === 'string' && hex.test(color) ? [[token, color.toLowerCase()]] : [];
        }),
      );
      if (Object.keys(valid).length) colors[mode] = valid;
    }
    if (Object.keys(colors).length) theme.colors = colors;
  }
  const entries: Partial<ThemeTokens> = {
    fontBody: pick(themeFonts, value.fontBody),
    fontHeading: pick(themeFonts, value.fontHeading),
    fontScale: whole(value.fontScale, fontScaleRange),
    radius: whole(value.radius, radiusRange),
    density: pick(themeDensities, value.density),
    navigation: pick(themeNavigation, value.navigation),
    signInLayout: pick(themeSignInLayouts, value.signInLayout),
  };
  for (const [key, token] of Object.entries(entries)) {
    if (token !== undefined) Object.assign(theme, { [key]: token });
  }
  return theme;
}

/** The custom properties and <html> attributes a theme sets in one mode; empty for the defaults. */
export function themeStyle(theme: ThemeTokens, mode: ThemeMode) {
  const properties: Record<string, string> = {};
  const attributes: Record<string, string> = {};
  for (const [token, value] of Object.entries(theme.colors?.[mode] ?? {})) {
    // The light navigation takes the surface colours; the sidebar colours are for the dark navigation only.
    if (theme.navigation === 'LIGHT' && (token === 'sidebar' || token === 'sidebarText')) continue;
    if (value && value !== defaultColors[mode][token as ThemeColor]) {
      properties[colorVariables[token as ThemeColor]] = value;
    }
  }
  if (theme.fontBody && theme.fontBody !== themeDefaults.fontBody) {
    properties['--font-body'] = fontStacks[theme.fontBody];
  }
  if (theme.fontHeading && theme.fontHeading !== themeDefaults.fontHeading) {
    properties['--font-heading'] = fontStacks[theme.fontHeading];
  }
  if (theme.fontScale !== undefined && theme.fontScale !== themeDefaults.fontScale) {
    properties['--font-scale'] = String(theme.fontScale / 100);
  }
  if (theme.radius !== undefined && theme.radius !== themeDefaults.radius) {
    properties['--radius-base'] = `${theme.radius}px`;
  }
  if (theme.density && theme.density !== themeDefaults.density)
    attributes.density = theme.density.toLowerCase();
  if (theme.navigation === 'LIGHT') attributes.nav = 'light';
  if (theme.signInLayout && theme.signInLayout !== themeDefaults.signInLayout) {
    attributes.signIn = theme.signInLayout.toLowerCase().replace('_', '-');
  }
  return { properties, attributes };
}

/** Applies a theme to `root` and returns the function that removes exactly what it set. */
export function applyTheme(root: HTMLElement, theme: ThemeTokens, mode: ThemeMode) {
  const { properties, attributes } = themeStyle(sanitizeTheme(theme), mode);
  for (const [name, value] of Object.entries(properties)) root.style.setProperty(name, value);
  Object.assign(root.dataset, attributes);
  return () => {
    for (const name of Object.keys(properties)) root.style.removeProperty(name);
    for (const name of Object.keys(attributes)) delete root.dataset[name];
  };
}

/** The colours of one mode after the overrides (for the admin form). */
export function resolvedColors(theme: ThemeTokens, mode: ThemeMode) {
  return { ...defaultColors[mode], ...theme.colors?.[mode] };
}

/**
 * The signed-in workspace's theme, cached so that a reload shows it before `/api/auth/me` answers (MB-1f session
 * cache, `lib/browserStorage.ts`). It belongs to that account's session: sign-out, a forced sign-out, an operator and
 * any other account or workspace remove it, so the sign-in page shows the default look until MB-2d brands it by host.
 */
export function cachedTheme(): ThemeTokens {
  try {
    return sanitizeTheme(JSON.parse(readSessionCache('workspaceTheme') ?? 'null'));
  } catch {
    return {};
  }
}

/** Caches `owner`'s theme; an empty theme or no owner removes the cache. Blocked storage is ignored. */
export function cacheTheme(theme: ThemeTokens, owner: StorageOwner | null = null) {
  writeSessionCache('workspaceTheme', owner, Object.keys(theme).length ? JSON.stringify(theme) : null);
}
