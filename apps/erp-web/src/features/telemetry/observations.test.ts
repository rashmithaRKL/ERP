import { describe, expect, test } from 'vitest';
import { MAX_OBSERVATIONS, parseObservations } from './observations';

const event = { eventId: 'line-a_001', observedAt: '2026-01-15T08:30:00.123456789+05:30', state: 'RUNNING' };

describe('local telemetry files', () => {
  test('keeps explicit offsets and fractional precision for server preview', () => {
    const next = { ...event, eventId: 'line-a_002', observedAt: '2026-01-15T04:00:00Z', state: 'IDLE' };
    expect(parseObservations(JSON.stringify([event, next]))).toEqual([event, next]);
  });

  test('rejects malformed JSON', () => {
    expect(() => parseObservations('[')).toThrow(/valid JSON/);
  });

  test.each([
    { label: 'empty array', rows: [] },
    { label: 'object', rows: { observations: [event] } },
    { label: 'oversized array', rows: Array(MAX_OBSERVATIONS + 1).fill(event) },
  ])('rejects $label before preview', ({ rows }) => {
    expect(() => parseObservations(JSON.stringify(rows))).toThrow(/1–200 observations/);
  });

  test('rejects repeated event IDs and reports the second row', () => {
    expect(() => parseObservations(JSON.stringify([event, event]))).toThrow(/Row 2 repeats an eventId/);
  });

  test.each([
    { row: { ...event, observedAt: '2026-01-15T08:30:00' }, message: /time-zone offset/ },
    { row: { ...event, state: 'UNKNOWN' }, message: /RUNNING, IDLE or STOPPED/ },
    { row: { ...event, eventId: 'contains space' }, message: /needs an eventId/ },
    { row: { ...event, machineId: 'line-a' }, message: /must contain only/ },
  ])('rejects unrecognized event content', ({ row, message }) => {
    expect(() => parseObservations(JSON.stringify([row]))).toThrow(message);
  });
});
