import { describe, expect, it } from 'vitest';
import { findRoute, routes } from './routes';

describe('workspace pages', () => {
  it('includes Point of sale among Business pages for the authorized roles', () => {
    expect(routes.filter((route) => route.group === 'BUSINESS').map((route) => route.path)).toContain('/pos');
    expect(findRoute('/pos')).toMatchObject({
      label: 'Point of sale',
      roles: ['ADMIN', 'SALES', 'FINANCE', 'CASHIER'],
    });
  });
});
