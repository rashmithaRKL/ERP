import type { siText } from './si';

/** V135: the English wording the shop screens pass to `t()`; Sinhala lists every one, Tamil must match it. */
export type ShopText = keyof typeof siText;
