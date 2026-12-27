import type { siNotifications } from '../si/notifications';

/** V135 shop words, Tamil: notifications; needs native-speaker review (docs/FEATURES.md, "Shop languages"). */
export const taNotifications = {} satisfies Record<keyof typeof siNotifications, string>;
