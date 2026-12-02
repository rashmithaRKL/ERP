import { describe, expect, test } from 'vitest';
import {
  MACHINE_HISTORY_PAGE,
  machineObservationsPath,
  observationState,
  telemetryAdminLink,
  utcTime,
} from './history';

describe('work center telemetry history', () => {
  test('requests the first page of one work center without a cursor', () => {
    expect(machineObservationsPath('bm01')).toBe(
      `/telemetry/observations?machineId=bm01&limit=${MACHINE_HISTORY_PAGE}`,
    );
  });

  test('passes the next cursor and encodes the identifiers', () => {
    expect(machineObservationsPath('a b&c', 'id/1', 5)).toBe(
      '/telemetry/observations?machineId=a+b%26c&limit=5&before=id%2F1',
    );
  });

  test('links administrators to the filtered telemetry tab', () => {
    expect(telemetryAdminLink('im02')).toBe('/settings?tab=telemetry&machineId=im02');
  });

  test.each([
    ['RUNNING', 'Running', 'green'],
    ['IDLE', 'Idle', 'amber'],
    ['STOPPED', 'Stopped', 'red'],
    ['PAUSED', 'PAUSED', 'gray'],
    [null, 'Unknown', 'gray'],
  ])('labels the %s state', (state, label, tone) => {
    expect(observationState(state)).toEqual({ label, tone });
  });

  test('formats instants in UTC and rejects anything else', () => {
    expect(utcTime('2026-01-15T08:30:00+05:30')).toBe('15 Jan 2026, 03:00:00');
    expect(utcTime('not a time')).toBeUndefined();
    expect(utcTime(42)).toBeUndefined();
    expect(utcTime(null)).toBeUndefined();
  });
});
