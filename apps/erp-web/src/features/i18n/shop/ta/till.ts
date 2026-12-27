import type { siTill } from '../si/till';

/** V135 shop words, Tamil: till; needs native-speaker review (docs/FEATURES.md, "Shop languages"). */
export const taTill = {} satisfies Record<keyof typeof siTill, string>;
