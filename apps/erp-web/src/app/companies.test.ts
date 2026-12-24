import { describe, expect, it } from 'vitest';
import { companyLabel, switchableCompanies } from './companies';

const main = { id: 't1', code: 'MAIN', name: 'DexLanka Plastics', role: 'ADMIN', primary_company: true };
const exportCo = { id: 'c2', code: 'EXPORT', name: 'DexLanka Exports', role: 'FINANCE' };

describe('company switcher', () => {
  it('stays hidden for a user with one membership, as before companies existed', () => {
    expect(switchableCompanies({})).toEqual([]);
    expect(switchableCompanies({ companies: [main] })).toEqual([]);
  });

  it('offers every membership when there are several', () => {
    expect(switchableCompanies({ companies: [main, exportCo] }).map((c) => c.code)).toEqual([
      'MAIN',
      'EXPORT',
    ]);
  });

  it('labels a company by code and name', () => {
    expect(companyLabel(exportCo)).toBe('EXPORT · DexLanka Exports');
  });
});
