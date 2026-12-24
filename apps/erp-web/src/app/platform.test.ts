import { afterEach, describe, expect, it } from 'vitest';
import { DEVICE_KEYS } from '../lib/browserStorage';
import {
  NATIVE_QUERY,
  SHEET_QUERY,
  canTransitionViews,
  detectPlatform,
  parseAppStyle,
  platformSnapshot,
  resolvePlatform,
  setAppStyle,
  startPlatform,
} from './platform';

const IPHONE = 'Mozilla/5.0 (iPhone; CPU iPhone OS 18_2 like Mac OS X) AppleWebKit/605.1.15 Mobile/15E148';
const IPAD = 'Mozilla/5.0 (iPad; CPU OS 17_5 like Mac OS X) AppleWebKit/605.1.15 Mobile/15E148';
const MAC =
  'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 Version/18.2 Safari/605.1.15';
const ANDROID =
  'Mozilla/5.0 (Linux; Android 15; PHB110) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36';
const WINDOWS = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0 Safari/537.36';

function memory(): Storage {
  const data = new Map<string, string>();
  return {
    get length() {
      return data.size;
    },
    clear: () => data.clear(),
    getItem: (key) => data.get(key) ?? null,
    key: (index) => [...data.keys()][index] ?? null,
    removeItem: (key) => void data.delete(key),
    setItem: (key, value) => void data.set(key, String(value)),
  };
}

/** A viewport: `matches` lists the media queries that currently match; `resize` changes them and notifies. */
function viewport(matching: string[]) {
  const listeners = new Map<string, Set<() => void>>();
  let current = new Set(matching);
  const matchMedia = (query: string) =>
    ({
      get matches() {
        return current.has(query);
      },
      media: query,
      addEventListener: (_: string, listener: () => void) => {
        if (!listeners.has(query)) listeners.set(query, new Set());
        listeners.get(query)!.add(listener);
      },
      removeEventListener: (_: string, listener: () => void) => listeners.get(query)?.delete(listener),
    }) as unknown as MediaQueryList;
  const resize = (next: string[]) => {
    current = new Set(next);
    listeners.forEach((set) => set.forEach((listener) => listener()));
  };
  return { matchMedia, resize };
}

const phone = [NATIVE_QUERY, SHEET_QUERY];
const tablet = [NATIVE_QUERY];

function start(userAgent: string, touchPoints: number, matching: string[], storage = memory()) {
  const root = { dataset: {} as DOMStringMap } as HTMLElement;
  const screen = viewport(matching);
  stop = startPlatform({ root, userAgent, touchPoints, storage, matchMedia: screen.matchMedia });
  return { root, storage, screen };
}

let stop: (() => void) | undefined;
afterEach(() => {
  stop?.();
  stop = undefined;
});

describe('platform detection', () => {
  it('recognizes iPhone, iPad and iPadOS (a Mac with touch points) as iOS, and Android', () => {
    expect(detectPlatform(IPHONE, 5)).toBe('ios');
    expect(detectPlatform(IPAD, 5)).toBe('ios');
    expect(detectPlatform(MAC, 5)).toBe('ios');
    expect(detectPlatform(MAC, 0)).toBe('desktop');
    expect(detectPlatform(ANDROID, 5)).toBe('android');
    expect(detectPlatform(WINDOWS, 0)).toBe('desktop');
    expect(detectPlatform(WINDOWS, 10)).toBe('desktop');
  });

  it('lets the App style setting override the device, and Classic turns the native styles off', () => {
    expect(resolvePlatform('auto', 'ios')).toBe('ios');
    expect(resolvePlatform('auto', 'desktop')).toBe('desktop');
    expect(resolvePlatform('ios', 'android')).toBe('ios');
    expect(resolvePlatform('android', 'ios')).toBe('android');
    expect(resolvePlatform('android', 'desktop')).toBe('android');
    expect(resolvePlatform('classic', 'ios')).toBe('desktop');
    expect(resolvePlatform('classic', 'android')).toBe('desktop');
  });

  it('reads an unknown or missing saved value as Automatic', () => {
    expect(parseAppStyle(null)).toBe('auto');
    expect(parseAppStyle('glass')).toBe('auto');
    expect(parseAppStyle('android')).toBe('android');
  });
});

describe('platform attributes on <html>', () => {
  it('marks an iPhone at phone width as iOS glass with bottom sheets', () => {
    const { root } = start(IPHONE, 5, phone);
    expect(root.dataset).toMatchObject({
      platform: 'ios',
      erpPlatform: 'apple',
      appStyle: 'auto',
      native: '',
    });
    expect(platformSnapshot()).toMatchObject({ platform: 'ios', native: true, sheet: true });
  });

  it('marks an Android tablet as Android without bottom sheets', () => {
    const { root } = start(ANDROID, 5, tablet);
    expect(root.dataset).toMatchObject({ platform: 'android', erpPlatform: 'android', native: '' });
    expect(platformSnapshot()).toMatchObject({ native: true, sheet: false });
  });

  it('leaves a desktop exactly as before', () => {
    const { root } = start(WINDOWS, 0, []);
    expect(root.dataset).toMatchObject({ platform: 'desktop', erpPlatform: 'standard' });
    expect('native' in root.dataset).toBe(false);
    expect(canTransitionViews()).toBe(false);
  });

  it('applies an override chosen on a desktop only once the window is narrow', () => {
    const { root, screen } = start(WINDOWS, 0, []);
    setAppStyle('ios');
    expect(root.dataset.platform).toBe('ios');
    expect('native' in root.dataset).toBe(false);
    screen.resize(phone);
    expect('native' in root.dataset).toBe(true);
    expect(platformSnapshot().sheet).toBe(true);
    screen.resize([]);
    expect('native' in root.dataset).toBe(false);
  });

  it('saves the setting per device and restores it on the next start', () => {
    const storage = memory();
    const first = start(IPHONE, 5, phone, storage);
    setAppStyle('android');
    expect(storage.getItem(DEVICE_KEYS.appStyle)).toBe('android');
    expect(first.root.dataset).toMatchObject({
      platform: 'android',
      erpPlatform: 'android',
      appStyle: 'android',
    });
    stop?.();
    const second = start(IPHONE, 5, phone, storage);
    expect(second.root.dataset).toMatchObject({ platform: 'android', appStyle: 'android', native: '' });
  });

  it('turns the native styles off with Classic and back on with Automatic', () => {
    const { root, storage } = start(ANDROID, 5, phone);
    setAppStyle('classic');
    expect(root.dataset).toMatchObject({ platform: 'desktop', erpPlatform: 'standard', appStyle: 'classic' });
    expect('native' in root.dataset).toBe(false);
    expect(storage.getItem(DEVICE_KEYS.appStyle)).toBe('classic');
    setAppStyle('auto');
    expect(root.dataset).toMatchObject({ platform: 'android', native: '' });
  });
});
