import { afterEach, describe, expect, it, vi } from 'vitest';
import { SESSION_KEYS } from '../../lib/browserStorage';
import { contrastMessage } from './ThemeForm';
import {
  applyTheme,
  cachedTheme,
  cacheTheme,
  colorVariables,
  defaultColors,
  fontStacks,
  sanitizeTheme,
  themeColors,
  themeStyle,
} from './themeTokens';
import { safeMode } from './useWorkspaceTheme';

/** A stand-in for <html>: inline custom properties and data attributes (Vitest runs without a DOM). */
function fakeRoot() {
  const properties = new Map<string, string>();
  const root = {
    style: {
      setProperty: (name: string, value: string) => properties.set(name, value),
      removeProperty: (name: string) => properties.delete(name),
    },
    dataset: {} as Record<string, string>,
  };
  return { root: root as unknown as HTMLElement, properties, dataset: root.dataset };
}

async function stylesheet(name: string) {
  // The stylesheet as written (Vitest turns CSS imports into empty modules); node:fs without @types/node.
  const fs = (await import(/* @vite-ignore */ 'node:' + 'fs')) as {
    readFileSync: (path: URL, encoding: 'utf8') => string;
  };
  return fs.readFileSync(new URL(name, import.meta.url), 'utf8');
}

/** The custom properties of every top-level rule whose selector is exactly `selector`, later rules winning. */
function declarations(css: string, selector: string) {
  const result: Record<string, string> = {};
  for (const [, head, body] of css.replaceAll(/\/\*[\s\S]*?\*\//g, '').matchAll(/([^{}]+)\{([^{}]*)\}/g)) {
    if (head.trim() !== selector) continue;
    for (const part of body.split(';')) {
      const [name, value] = part.split(/:(.*)/s).map((text) => text?.trim());
      if (name?.startsWith('--') && value) result[name] = value;
    }
  }
  return result;
}

const long = (hex: string) => (hex.length === 4 ? `#${[...hex.slice(1)].map((c) => c + c).join('')}` : hex);

describe('V110 theme tokens', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('defaults are the values styles.css renders today, in light and dark', async () => {
    const css = await stylesheet('../../styles.css');
    const light = declarations(css, ':root');
    const dark = declarations(css, ':root[data-theme=dark]');
    for (const token of themeColors) {
      const variable = colorVariables[token];
      const lightValue = light[variable];
      expect(long(lightValue), `light ${token}`).toBe(defaultColors.light[token]);
      // Dark mode inherits what the dark rule leaves out (the sidebar colours).
      expect(long(dark[variable] ?? lightValue), `dark ${token}`).toBe(defaultColors.dark[token]);
    }
    const root = declarations(css, ':root');
    expect(root['--font-body']).toBe(fontStacks.DM_SANS.replaceAll(', ', ','));
    expect(root['--font-heading']).toBe(fontStacks.MANROPE.replaceAll(', ', ','));
    expect(root['--font-scale']).toBe('1');
    expect(root['--radius-base']).toBe('5px');
  });

  it('a workspace without a theme sets nothing', () => {
    const { root, properties, dataset } = fakeRoot();
    applyTheme(root, {}, 'light');
    applyTheme(
      root,
      sanitizeTheme({ colors: { light: defaultColors.light }, radius: 5, density: 'COMFORTABLE' }),
      'dark',
    );
    expect(properties.size).toBe(0);
    expect(dataset).toEqual({});
  });

  it('applies the colours of the current mode and removes exactly what it set', () => {
    const { root, properties, dataset } = fakeRoot();
    properties.set('--workspace-accent', '#123456');
    const theme = {
      colors: { light: { text: '#0B1F3A', danger: '#8f1d2c' }, dark: { text: '#f0f0f0' } },
      fontHeading: 'SERIF' as const,
      fontScale: 110,
      radius: 0,
      density: 'COMPACT' as const,
      navigation: 'LIGHT' as const,
      signInLayout: 'SPLIT_REVERSED' as const,
    };
    const removeLight = applyTheme(root, theme, 'light');
    expect(Object.fromEntries(properties)).toEqual({
      '--workspace-accent': '#123456',
      '--text': '#0b1f3a',
      '--tone-red': '#8f1d2c',
      '--font-heading': fontStacks.SERIF,
      '--font-scale': '1.1',
      '--radius-base': '0px',
    });
    expect(dataset).toEqual({ density: 'compact', nav: 'light', signIn: 'split-reversed' });
    removeLight();
    const removeDark = applyTheme(root, theme, 'dark');
    expect(properties.get('--text')).toBe('#f0f0f0');
    expect(properties.has('--tone-red')).toBe(false);
    removeDark();
    expect(Object.fromEntries(properties)).toEqual({ '--workspace-accent': '#123456' });
    expect(dataset).toEqual({});
  });

  it('ignores anything that is not a hex colour, a listed id or an in-range whole number', () => {
    const theme = sanitizeTheme({
      colors: {
        light: {
          text: '#123456;background:url(x)',
          surface: 'red',
          heading: '#abc',
          muted: '#A1B2C3',
          bogus: '#000000',
        },
        sepia: { text: '#000000' },
      },
      fontBody: "'Comic Sans', url(https://evil.example/font.woff)",
      fontHeading: 'MANROPE',
      fontScale: 100.5,
      radius: 40,
      density: 'TIGHT',
      navigation: 'LIGHT',
      signInLayout: '<script>',
      css: 'body{display:none}',
    });
    expect(theme).toEqual({
      colors: { light: { muted: '#a1b2c3' } },
      fontHeading: 'MANROPE',
      navigation: 'LIGHT',
    });
    expect(sanitizeTheme('#fff')).toEqual({});
    expect(sanitizeTheme([{ radius: 3 }])).toEqual({});
    expect(themeStyle(sanitizeTheme({ fontBody: 'url(x)' }), 'light').properties).toEqual({});
  });

  it('caches the theme for its account only and drops a tampered or ownerless cache', () => {
    const store = new Map<string, string>();
    vi.stubGlobal('localStorage', {
      getItem: (k: string) => store.get(k) ?? null,
      setItem: (k: string, v: string) => store.set(k, v),
      removeItem: (k: string) => store.delete(k),
    });
    const owner = { tenantId: 'acme', userId: 'alice' };
    const key = SESSION_KEYS.workspaceTheme;
    cacheTheme({ signInLayout: 'CENTERED' }, owner);
    expect(cachedTheme()).toEqual({ signInLayout: 'CENTERED' });
    expect(JSON.parse(store.get(key) ?? '{}')).toMatchObject({ tenant: 'acme', user: 'alice' });
    const tampered = JSON.stringify({ fontBody: 'url(x)', colors: { dark: { text: 'expression(1)' } } });
    store.set(key, JSON.stringify({ tenant: 'acme', user: 'alice', value: tampered }));
    expect(cachedTheme()).toEqual({});
    store.set(key, '{not json');
    expect(cachedTheme()).toEqual({});
    // The V110 shape (a bare theme with no owner) is never shown.
    store.set(key, JSON.stringify({ signInLayout: 'CENTERED' }));
    expect(cachedTheme()).toEqual({});
    cacheTheme({ signInLayout: 'CENTERED' });
    expect(store.has(key)).toBe(false);
    cacheTheme({ signInLayout: 'CENTERED' }, owner);
    cacheTheme({}, owner);
    expect(store.has(key)).toBe(false);
  });

  it('describes a contrast warning in words', () => {
    expect(
      contrastMessage({
        mode: 'dark',
        foreground: 'sidebarText',
        background: 'sidebar',
        ratio: 1.2,
        minimum: 4.5,
      }),
    ).toBe(
      'Dark theme: Navigation text on navigation background is 1.20:1, below the WCAG AA minimum of 4.5:1.',
    );
  });

  it('the shell stylesheet uses the tokens instead of hard-coded fonts, sizes and radii', async () => {
    const css = await stylesheet('../../styles.css');
    expect(css).not.toMatch(/font-size: ?\d*\.?\d+px/);
    expect(css).not.toMatch(/border-radius: ?(3|4|5|6|7|8|10)px/);
    expect(css.split('\n').slice(1).join('\n')).not.toMatch(/'(Manrope|DM Sans) Variable'/);
    expect(css).toContain(":root[data-sign-in='centered'] .login-story { display: none; }");
    expect(css).toContain(
      ":root[data-nav='light'] .sidebar { --nav-bg: var(--surface); --nav-text: var(--secondary);",
    );
  });

  it('light navigation recolours only the sidebar: the sign-in panel and POS keep their colours', async () => {
    const css = await stylesheet('../../styles.css');
    const rules = [...css.replaceAll(/\/\*[\s\S]*?\*\//g, '').matchAll(/([^{}]+)\{([^{}]*)\}/g)];
    for (const [, head, body] of rules.filter(([, head]) => head.includes("data-nav='light'"))) {
      // Every light-navigation rule targets .sidebar or something inside it, and none redefines --sidebar itself.
      for (const selector of head.split(/,(?![^(]*\))/)) expect(selector, selector).toMatch(/\.sidebar\b/);
      expect(body).not.toMatch(/--sidebar\s*:/);
      expect(body).not.toMatch(/--login-panel/);
    }
    expect(declarations(css, ':root')['--login-panel']).toBe('#111b2b');
    expect(css).toContain('.login-story{background:var(--login-panel);');
    // The POS selected tile reads --sidebar, which no theme token and no navigation style changes.
    const pos = await stylesheet('../pos/pos-sale.css');
    expect(pos).toMatch(/var\(--sidebar\)/);
    expect(Object.values(colorVariables)).not.toContain('--sidebar');
  });

  it('skips the sidebar colours with the light navigation', () => {
    const colors = { light: { sidebar: '#ffffff', sidebarText: '#f4f4f4', text: '#101010' } };
    expect(themeStyle({ colors }, 'light').properties).toEqual({
      '--nav-bg': '#ffffff',
      '--nav-text': '#f4f4f4',
      '--text': '#101010',
    });
    expect(themeStyle({ colors, navigation: 'LIGHT' }, 'light')).toEqual({
      properties: { '--text': '#101010' },
      attributes: { nav: 'light' },
    });
  });

  it('?theme=default turns the theme off for the page load', () => {
    expect(safeMode('?theme=default')).toBe(true);
    expect(safeMode('?x=1&theme=default')).toBe(true);
    expect(safeMode('?theme=dark')).toBe(false);
    expect(safeMode('')).toBe(false);
  });

  it('keeps phone form fields at 16px or more at any text size (no iOS zoom on focus)', async () => {
    const css = await stylesheet('../../app/adaptiveWorkspace.css');
    expect(css).not.toMatch(/font-size: calc\(16px \* var\(--font-scale\)\)/);
    expect(css.match(/font-size: max\(16px, calc\(16px \* var\(--font-scale\)\)\)/g)).toHaveLength(3);
  });
});
