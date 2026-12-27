import type { siBranches } from '../si/branches';

/** V135 shop words, Tamil: branches; needs native-speaker review (docs/FEATURES.md, "Shop languages"). */
export const taBranches = {} satisfies Record<keyof typeof siBranches, string>;
