import { describe, expect, it } from 'vitest';
import { buildLabel } from './BuildVersion';

describe('buildLabel (MB-14a)', () => {
  it('shows the version, the abbreviated commit and the build date', () => {
    expect(
      buildLabel({ version: '0.1.0', commit: '1a2b3c4d5e6f', buildTime: '2026-12-22T02:25:38.631Z' }),
    ).toBe('Version 0.1.0 · build 1a2b3c4d5e6f · 22 Dec 2026');
  });

  it('shows only the version to roles that do not get the build details', () => {
    expect(buildLabel({ version: '0.1.0' })).toBe('Version 0.1.0');
  });

  it('leaves out an unknown commit and a missing or invalid build time', () => {
    expect(buildLabel({ version: '0.1.0', commit: 'unknown', buildTime: null })).toBe('Version 0.1.0');
    expect(buildLabel({ version: 'dev', commit: 'unknown', buildTime: 'not a date' })).toBe('Version dev');
  });
});
