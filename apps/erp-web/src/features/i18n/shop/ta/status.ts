import type { siStatus } from '../si/status';

/** V135 shop words, Tamil: status; needs native-speaker review (docs/FEATURES.md, "Shop languages"). */
export const taStatus = {} satisfies Record<keyof typeof siStatus, string>;
