import type { ShopCatalog } from '../../catalog';
import { taCommon } from './common';
import { taShell } from './shell';
import { taTill } from './till';
import { taHistory } from './history';
import { taCakes } from './cakes';
import { taBake } from './bake';
import { taWaste } from './waste';
import { taOverview } from './overview';
import { taNotifications } from './notifications';
import { taBranches } from './branches';
import { taWholesale } from './wholesale';
import { taStatus } from './status';

/** V135: every Tamil shop word in one lazy chunk (`loadShopCatalog`). Needs native-speaker review. */
export const taText = {
  ...taCommon,
  ...taShell,
  ...taTill,
  ...taHistory,
  ...taCakes,
  ...taBake,
  ...taWaste,
  ...taOverview,
  ...taNotifications,
  ...taBranches,
  ...taWholesale,
};

export const taAreas = {
  common: taCommon,
  shell: taShell,
  till: taTill,
  history: taHistory,
  cakes: taCakes,
  bake: taBake,
  waste: taWaste,
  overview: taOverview,
  notifications: taNotifications,
  branches: taBranches,
  wholesale: taWholesale,
};

export default { text: taText, status: taStatus } satisfies ShopCatalog;
