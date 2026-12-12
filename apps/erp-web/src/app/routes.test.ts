import { describe, expect, it } from 'vitest';
import { findRoute, routes } from './routes';

describe('terminal pages', () => {
  it('runs only the point of sale as a full-height terminal page', () => {
    expect(routes.filter((route) => route.terminal).map((route) => route.path)).toEqual(['/pos']);
    expect(findRoute('/pos')?.terminal).toBe(true);
  });
});
