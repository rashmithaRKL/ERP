export const MAX_OBSERVATIONS = 200;
export const MAX_FILE_BYTES = 128 * 1024;
export const SOURCE_KEY = /^[A-Za-z0-9._-]{1,64}$/;
const EVENT_ID = /^[A-Za-z0-9._-]{1,100}$/;
const TIMESTAMP_WITH_OFFSET = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(?::\d{2}(?:\.\d{1,9})?)?(?:Z|[+-]\d{2}:\d{2})$/;
const STATES = ['RUNNING', 'IDLE', 'STOPPED'] as const;

type State = (typeof STATES)[number];

export type Observation = { eventId: string; observedAt: string; state: State };
export type Batch = { source: string; machineId: string; observations: Observation[] };
export type ImportCounts = { accepted: number; duplicates: number; total: number };

/** Parse the local file before sending the batch for the server's authoritative preview. */
export function parseObservations(content: string): Observation[] {
  let rows: unknown;
  try {
    rows = JSON.parse(content);
  } catch {
    throw new Error('The file is not valid JSON.');
  }
  if (!Array.isArray(rows) || rows.length === 0 || rows.length > MAX_OBSERVATIONS) {
    throw new Error(`Provide a JSON array containing 1–${MAX_OBSERVATIONS} observations.`);
  }

  const eventIds = new Set<string>();
  return rows.map((row: unknown, index) => {
    const label = `Row ${index + 1}`;
    if (!row || typeof row !== 'object' || Array.isArray(row) || Object.keys(row).length !== 3) {
      throw new Error(`${label} must contain only eventId, observedAt and state.`);
    }
    const { eventId, observedAt, state } = row as Record<string, unknown>;
    if (typeof eventId !== 'string' || !EVENT_ID.test(eventId)) {
      throw new Error(`${label} needs an eventId of 1–100 letters, numbers, dots, underscores or hyphens.`);
    }
    if (eventIds.has(eventId)) throw new Error(`${label} repeats an eventId from this file.`);
    eventIds.add(eventId);
    if (
      typeof observedAt !== 'string' ||
      !TIMESTAMP_WITH_OFFSET.test(observedAt) ||
      !Number.isFinite(Date.parse(observedAt))
    ) {
      throw new Error(`${label} needs an ISO 8601 observedAt timestamp with a time-zone offset.`);
    }
    if (!STATES.includes(state as State)) {
      throw new Error(`${label} must use RUNNING, IDLE or STOPPED for state.`);
    }
    return { eventId, observedAt, state: state as State };
  });
}
