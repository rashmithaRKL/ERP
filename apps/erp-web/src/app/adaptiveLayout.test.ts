import { describe, expect, it } from 'vitest';
import { mobileAppearance, quickDestinations } from './adaptiveLayout';

describe('adaptive workspace', () => {
  it('recognizes Apple touch devices and Android without a device model list', () => {
    expect(mobileAppearance('Mozilla (iPhone; CPU iPhone OS)', 5)).toBe('apple');
    expect(mobileAppearance('Mozilla (Macintosh; Intel Mac OS X)', 5)).toBe('apple');
    expect(mobileAppearance('Mozilla (Macintosh; Intel Mac OS X)', 0)).toBe('standard');
    expect(mobileAppearance('Mozilla (Linux; Android 16)', 5)).toBe('android');
  });

  it('keeps mobile shortcuts within the role and subscription destinations it receives', () => {
    const visible = ['/', '/inventory', '/quality', '/traceability', '/manufacturing'].map((path) => ({
      path,
    }));
    expect(quickDestinations(visible, 'QUALITY').map(({ path }) => path)).toEqual([
      '/',
      '/quality',
      '/traceability',
      '/inventory',
    ]);
    expect(quickDestinations(visible, 'FINANCE').map(({ path }) => path)).toEqual([
      '/',
      '/inventory',
      '/manufacturing',
      '/quality',
    ]);
  });

  it('puts Workforce first among the shortcuts of the HR role', () => {
    const visible = ['/', '/inventory', '/workforce', '/traceability'].map((path) => ({ path }));
    expect(quickDestinations(visible, 'HR').map(({ path }) => path)).toEqual([
      '/',
      '/workforce',
      '/inventory',
      '/traceability',
    ]);
  });
});
