/** Observations per page in a work center's drawer (V34). */
export const MACHINE_HISTORY_PAGE = 10;

const STATES: Record<string, { label: string; tone: string }> = {
  RUNNING: { label: 'Running', tone: 'green' },
  IDLE: { label: 'Idle', tone: 'amber' },
  STOPPED: { label: 'Stopped', tone: 'red' },
};

const utcFormat = new Intl.DateTimeFormat('en-GB', {
  dateStyle: 'medium',
  timeStyle: 'medium',
  timeZone: 'UTC',
});

/** One work center's observations, newest first; `before` is the previous page's `next` cursor. */
export function machineObservationsPath(machineId: string, before = '', limit = MACHINE_HISTORY_PAGE) {
  const search = new URLSearchParams({ machineId, limit: String(limit) });
  if (before) search.set('before', before);
  return `/telemetry/observations?${search}`;
}

/** Administration → Telemetry, with the observation history filtered to this work center. */
export function telemetryAdminLink(machineId: string) {
  return `/settings?${new URLSearchParams({ tab: 'telemetry', machineId })}`;
}

/** Label and badge tone of an observed state; an unknown value is shown as received, in grey. */
export function observationState(state: unknown) {
  const value = typeof state === 'string' ? state : '';
  return STATES[value] ?? { label: value || 'Unknown', tone: 'gray' };
}

/** An ISO instant in UTC (`15 Jan 2026, 03:00:00`), or undefined when it is not a valid timestamp. */
export function utcTime(value: unknown) {
  if (typeof value !== 'string') return undefined;
  const time = new Date(value);
  return Number.isNaN(time.getTime()) ? undefined : utcFormat.format(time);
}
