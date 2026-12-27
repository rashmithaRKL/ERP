import type { ShopCatalog } from '../../catalog';
import { siCommon } from './common';
import { siShell } from './shell';
import { siTill } from './till';
import { siHistory } from './history';
import { siCakes } from './cakes';
import { siBake } from './bake';
import { siWaste } from './waste';
import { siOverview } from './overview';
import { siNotifications } from './notifications';
import { siBranches } from './branches';
import { siWholesale } from './wholesale';
import { siStatus } from './status';

/** V135: every Sinhala shop word in one lazy chunk (`loadShopCatalog`). Needs native-speaker review. */
export const siText = {
  ...siCommon,
  ...siShell,
  ...siTill,
  ...siHistory,
  ...siCakes,
  ...siBake,
  ...siWaste,
  ...siOverview,
  ...siNotifications,
  ...siBranches,
  ...siWholesale,
};

export const siAreas = {
  common: siCommon,
  shell: siShell,
  till: siTill,
  history: siHistory,
  cakes: siCakes,
  bake: siBake,
  waste: siWaste,
  overview: siOverview,
  notifications: siNotifications,
  branches: siBranches,
  wholesale: siWholesale,
};

export default { text: siText, status: siStatus } satisfies ShopCatalog;
