import { useSyncExternalStore } from 'react';
import { flushSync } from 'react-dom';
import { getBrowserStorage, readDevice, writeDevice } from '../lib/browserStorage';

/**
 * Native app styles (iOS glass, Android) for phones and tablets. `<html data-platform>` names the style in use
 * (`ios`, `android` or `desktop`); `data-erp-platform` keeps the older names (`apple`, `android`, `standard`) for
 * adaptiveWorkspace.css. The styles apply only where `NATIVE_QUERY` matches, so a desktop window stays as it was
 * unless the device setting picks a style and the window is narrowed.
 */
export type Platform = 'ios' | 'android' | 'desktop';
/** Settings → Appearance → App style, kept per device. */
export type AppStyle = 'auto' | 'ios' | 'android' | 'classic';
export const APP_STYLES: readonly AppStyle[] = ['auto', 'ios', 'android', 'classic'];
export const APP_STYLE_LABELS: Record<AppStyle, string> = {
  auto: 'Automatic',
  ios: 'iOS glass',
  android: 'Android',
  classic: 'Classic',
};

/** Phones, tablets and narrow windows: the width and pointer the CSS of the native styles is written for. */
export const NATIVE_QUERY = '(max-width: 1024px), (pointer: coarse)';
/** Phone width: dialogs and drawers open as bottom sheets. */
export const SHEET_QUERY = '(max-width: 700px)';

const LEGACY: Record<Platform, string> = { ios: 'apple', android: 'android', desktop: 'standard' };

/** iPhone, iPod and iPad (iPadOS reports a Mac with touch points) or Android; everything else is a desktop. */
export function detectPlatform(userAgent: string, touchPoints: number): Platform {
  if (/iPad|iPhone|iPod/i.test(userAgent) || (/Macintosh/i.test(userAgent) && touchPoints > 1)) return 'ios';
  if (/Android/i.test(userAgent)) return 'android';
  return 'desktop';
}

export function legacyPlatform(platform: Platform) {
  return LEGACY[platform];
}

export function parseAppStyle(value: string | null | undefined): AppStyle {
  return APP_STYLES.includes(value as AppStyle) ? (value as AppStyle) : 'auto';
}

/** The style in use: the device's own unless the setting picks one; Classic is today's look everywhere. */
export function resolvePlatform(style: AppStyle, detected: Platform): Platform {
  if (style === 'auto') return detected;
  return style === 'classic' ? 'desktop' : style;
}

type Environment = {
  root: HTMLElement;
  userAgent: string;
  touchPoints: number;
  storage?: Storage;
  matchMedia?: (query: string) => MediaQueryList;
};

type Snapshot = {
  style: AppStyle;
  detected: Platform;
  platform: Platform;
  /** A native style applies at this width and pointer (`NATIVE_QUERY`). */
  native: boolean;
  /** Dialogs open as bottom sheets (`SHEET_QUERY`). */
  sheet: boolean;
};

const desktop: Snapshot = {
  style: 'auto',
  detected: 'desktop',
  platform: 'desktop',
  native: false,
  sheet: false,
};
let env: Environment | null = null;
let current: Snapshot = desktop;
const listeners = new Set<() => void>();

function matches(query: string) {
  try {
    return !!env?.matchMedia?.(query).matches;
  } catch {
    return false;
  }
}

function compute(style: AppStyle): Snapshot {
  if (!env) return desktop;
  const detected = detectPlatform(env.userAgent, env.touchPoints);
  const platform = resolvePlatform(style, detected);
  const native = platform !== 'desktop' && matches(NATIVE_QUERY);
  return { style, detected, platform, native, sheet: native && matches(SHEET_QUERY) };
}

function publish(next: Snapshot) {
  const changed = (Object.keys(next) as (keyof Snapshot)[]).some((key) => next[key] !== current[key]);
  current = next;
  if (env) {
    const { dataset } = env.root;
    dataset.platform = next.platform;
    dataset.erpPlatform = legacyPlatform(next.platform);
    dataset.appStyle = next.style;
    if (next.native) dataset.native = '';
    else delete dataset.native;
  }
  if (changed) listeners.forEach((listener) => listener());
}

export function platformSnapshot(): Snapshot {
  return current;
}

/** Saves the device setting and applies it at once (no reload). */
export function setAppStyle(style: AppStyle) {
  writeDevice('appStyle', style, env?.storage);
  publish(compute(style));
  syncThemeColor();
}

function subscribe(listener: () => void) {
  listeners.add(listener);
  return () => void listeners.delete(listener);
}

/** The style in use and the device setting, updated when either the setting or the viewport changes. */
export function usePlatform() {
  return useSyncExternalStore(subscribe, platformSnapshot, () => desktop);
}

/**
 * Sets the attributes on `<html>` before the first render and keeps them, the theme colour, the scroll state of the
 * large title and the touch ripple in step. Returns the clean-up (tests).
 */
export function startPlatform(
  environment: Environment = {
    root: document.documentElement,
    userAgent: navigator.userAgent,
    touchPoints: navigator.maxTouchPoints ?? 0,
    storage: getBrowserStorage(),
    matchMedia: globalThis.matchMedia?.bind(globalThis),
  },
) {
  env = environment;
  publish(compute(parseAppStyle(readDevice('appStyle', environment.storage))));
  const cleanups: (() => void)[] = [];
  const queries = [NATIVE_QUERY, SHEET_QUERY].flatMap((query) => {
    try {
      return environment.matchMedia ? [environment.matchMedia(query)] : [];
    } catch {
      return [];
    }
  });
  const onViewport = () => publish(compute(current.style));
  for (const query of queries) {
    query.addEventListener?.('change', onViewport);
    cleanups.push(() => query.removeEventListener?.('change', onViewport));
  }
  if (typeof window !== 'undefined' && environment.root === document.documentElement) {
    cleanups.push(watchThemeColor(), watchScroll(), watchRipple());
  }
  return () => {
    cleanups.forEach((cleanup) => cleanup());
    env = null;
    current = desktop;
  };
}

/** index.html's colour, kept for the desktop look. */
let desktopThemeColor: string | null = null;

/**
 * In a native style the browser bar (and an installed app's status bar) takes the colour of the app's top bar, in
 * light and dark mode; the desktop keeps index.html's colour.
 */
export function syncThemeColor() {
  if (typeof document === 'undefined') return;
  const metas = document.querySelectorAll<HTMLMetaElement>('meta[name="theme-color"]');
  desktopThemeColor ??= metas[0]?.content ?? null;
  const value = current.native && metas[0] ? barColor(metas[0]) : desktopThemeColor;
  if (!value) return;
  metas.forEach((meta) => {
    if (meta.content !== value) meta.content = value;
  });
}

/** The bar colour as `#rrggbb`: the token may be a `color-mix()`, which a theme-color meta does not read. */
function barColor(probe: HTMLElement) {
  probe.style.color = 'var(--app-bar-color, var(--bg))';
  const resolved = getComputedStyle(probe).color;
  const channels = resolved.match(/[\d.]+/g)?.map(Number);
  if (!channels || channels.length < 3) return resolved;
  const scale = resolved.startsWith('color(') ? 255 : 1;
  return `#${channels
    .slice(0, 3)
    .map((channel) =>
      Math.round(Math.min(255, Math.max(0, channel * scale)))
        .toString(16)
        .padStart(2, '0'),
    )
    .join('')}`;
}

function watchThemeColor() {
  let frame = 0;
  const schedule = () => {
    cancelAnimationFrame(frame);
    frame = requestAnimationFrame(syncThemeColor);
  };
  const observer = new MutationObserver(schedule);
  observer.observe(document.documentElement, {
    attributes: true,
    attributeFilter: ['data-theme', 'style', 'data-platform', 'data-native', 'data-workspace-accent'],
  });
  schedule();
  return () => {
    observer.disconnect();
    cancelAnimationFrame(frame);
  };
}

/**
 * `data-scrolled` (the bars turn to glass) and `data-title-collapsed` (the large title has scrolled under the top bar,
 * which then shows the page name). Only written when they change, and only in a native style.
 */
function watchScroll() {
  const root = document.documentElement;
  let frame = 0;
  const update = () => {
    frame = 0;
    const y = current.native ? window.scrollY : 0;
    toggle(root, 'scrolled', y > 4);
    toggle(root, 'titleCollapsed', y > 52);
  };
  const onScroll = () => {
    if (!frame) frame = requestAnimationFrame(update);
  };
  window.addEventListener('scroll', onScroll, { passive: true });
  const unsubscribe = subscribe(onScroll);
  return () => {
    window.removeEventListener('scroll', onScroll);
    unsubscribe();
    cancelAnimationFrame(frame);
  };
}

function toggle(root: HTMLElement, key: 'scrolled' | 'titleCollapsed', on: boolean) {
  if (on === key in root.dataset) return;
  if (on) root.dataset[key] = '';
  else delete root.dataset[key];
}

const RIPPLE =
  '.button, .icon-button, .adaptive-nav-item, .adaptive-directory a, .motion-tabs .tab-list > button';

/** Android: the press highlight grows from the touch point (the CSS reads `--ripple-x` / `--ripple-y`). */
function watchRipple() {
  const onDown = (event: PointerEvent) => {
    if (current.platform !== 'android' || !current.native) return;
    const target = event.target instanceof Element ? event.target.closest<HTMLElement>(RIPPLE) : null;
    if (!target) return;
    const box = target.getBoundingClientRect();
    target.style.setProperty('--ripple-x', `${Math.round(event.clientX - box.left)}px`);
    target.style.setProperty('--ripple-y', `${Math.round(event.clientY - box.top)}px`);
  };
  document.addEventListener('pointerdown', onDown, { passive: true, capture: true });
  return () => document.removeEventListener('pointerdown', onDown, { capture: true });
}

type ViewTransitionDocument = Document & {
  startViewTransition?: (update: () => void) => { finished: Promise<void> };
};

/** View transitions run in a native style when the browser has them and motion is not reduced. */
export function canTransitionViews() {
  if (typeof document === 'undefined' || !current.native) return false;
  if (typeof (document as ViewTransitionDocument).startViewTransition !== 'function') return false;
  if (document.documentElement.dataset.motion === 'reduced') return false;
  return !matches('(prefers-reduced-motion: reduce)');
}

/**
 * Runs a route change inside a view transition (the page slides or rises in while the bars stay put; see
 * native-common.css). Without the API, or with reduced motion, it just navigates and the CSS page entrance plays.
 */
export function navigateWithTransition(go: () => void) {
  if (!canTransitionViews()) return go();
  const root = document.documentElement;
  root.dataset.viewTransition = '';
  try {
    const transition = (document as ViewTransitionDocument).startViewTransition!(() => flushSync(go));
    void transition.finished.finally(() => delete root.dataset.viewTransition);
  } catch {
    delete root.dataset.viewTransition;
    go();
  }
}
