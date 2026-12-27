import { resolveLocale } from './locale';
import type { Locale } from './locale';
import type { ShopText } from './shop/keys';

const english = {
  'nav.WORKSPACE': 'WORKSPACE',
  'nav.MANUFACTURING': 'MANUFACTURING',
  'nav.BUSINESS': 'BUSINESS',
  'nav.favorites': 'FAVORITES',
  'shell.skipToContent': 'Skip to content',
  'shell.mainNavigation': 'Main navigation',
  'shell.quickNavigation': 'Quick navigation',
  'shell.home': 'Home',
  'shell.more': 'More',
  'shell.allPages': 'All pages',
  'shell.searchPages': 'Search pages',
  'shell.noMatchingPages': 'No matching pages',
  'shell.openNavigation': 'Open navigation',
  'shell.closeNavigation': 'Close navigation',
  'shell.manufacturingWorkspace': 'Manufacturing workspace',
  'shell.demoWorkspace': 'Demo workspace',
  'shell.factoryWorkspace': 'Factory workspace',
  'shell.businessWorkspace': 'Business workspace',
  'shell.exploreSampleData': 'Explore with sample data',
  'shell.operationalWorkspace': 'Your operational workspace',
  'shell.administration': 'Administration',
  'shell.helpResources': 'Help & resources',
  'shell.connectionAttention': 'Connection needs attention',
  'shell.localDeployment': 'Local deployment',
  'shell.workspace': 'Workspace',
  'shell.searchWorkspace': 'Search workspace',
  'shell.searchAnything': 'Search anything…',
  'shell.useLightTheme': 'Use light theme',
  'shell.useDarkTheme': 'Use dark theme',
  'shell.openProfile': 'Open profile menu',
  'shell.signOut': 'Sign out',
  'shell.toggleFavorite': 'Toggle page favorite',
  'shell.materialShortages': 'Material shortages',
  'shell.export': 'Export',
  'shell.exportSnapshot': 'Export snapshot',
  'shell.viewingSampleData': 'You’re viewing sample manufacturing data.',
  'shell.viewingSampleBusinessData': 'You’re viewing sample business data.',
  'shell.aboutWorkspace': 'About this workspace',
  'shell.connectionInterrupted': 'Connection interrupted',
  'shell.localServerConnected': 'Local server connected',
  'shell.refreshData': 'Refresh data',
  'shell.reportingPeriod': 'Reporting period',
  'shell.lastDays': 'Last {days} days',
  'shell.couldNotLoadWorkspace': 'We couldn’t load the workspace',
  'shell.retry': 'Retry',
  'shell.helpDocumentation': 'Help & documentation',
  'shell.dismissNotification': 'Dismiss notification',
  'settings.language': 'Interface language',
  'settings.languageScope': 'Applies to navigation and workspace controls in this browser.',
};

export type MessageKey = keyof typeof english;

const sinhala = {
  'nav.WORKSPACE': 'වැඩ අවකාශය',
  'nav.MANUFACTURING': 'නිෂ්පාදනය',
  'nav.BUSINESS': 'ව්‍යාපාරය',
  'nav.favorites': 'ප්‍රියතම',
  'shell.skipToContent': 'අන්තර්ගතයට යන්න',
  'shell.mainNavigation': 'ප්‍රධාන මෙනුව',
  'shell.quickNavigation': 'ඉක්මන් මෙනුව',
  'shell.home': 'මුල් පිටුව',
  'shell.more': 'තවත්',
  'shell.allPages': 'සියලු පිටු',
  'shell.searchPages': 'පිටු සොයන්න',
  'shell.noMatchingPages': 'ගැළපෙන පිටු නැත',
  'shell.openNavigation': 'මෙනුව විවෘත කරන්න',
  'shell.closeNavigation': 'මෙනුව වසන්න',
  'shell.manufacturingWorkspace': 'නිෂ්පාදන වැඩ අවකාශය',
  'shell.demoWorkspace': 'ආදර්ශ වැඩ අවකාශය',
  'shell.factoryWorkspace': 'කර්මාන්තශාලා වැඩ අවකාශය',
  'shell.businessWorkspace': 'ව්‍යාපාර වැඩ අවකාශය',
  'shell.exploreSampleData': 'නියැදි දත්ත සමඟ ගවේෂණය කරන්න',
  'shell.operationalWorkspace': 'ඔබේ මෙහෙයුම් වැඩ අවකාශය',
  'shell.administration': 'පරිපාලනය',
  'shell.helpResources': 'උදව් සහ සම්පත්',
  'shell.connectionAttention': 'සම්බන්ධතාවය පරීක්ෂා කරන්න',
  'shell.localDeployment': 'දේශීය පද්ධතිය',
  'shell.workspace': 'වැඩ අවකාශය',
  'shell.searchWorkspace': 'වැඩ අවකාශයේ සොයන්න',
  'shell.searchAnything': 'සොයන්න…',
  'shell.useLightTheme': 'ආලෝක තේමාව භාවිත කරන්න',
  'shell.useDarkTheme': 'අඳුරු තේමාව භාවිත කරන්න',
  'shell.openProfile': 'පැතිකඩ මෙනුව විවෘත කරන්න',
  'shell.signOut': 'ඉවත් වන්න',
  'shell.toggleFavorite': 'පිටුව ප්‍රියතම ලෙස එක් කරන්න හෝ ඉවත් කරන්න',
  'shell.materialShortages': 'ද්‍රව්‍ය හිඟය',
  'shell.export': 'අපනයනය',
  'shell.exportSnapshot': 'සීමිත දත්ත අපනයනය',
  'shell.viewingSampleData': 'ඔබ නියැදි නිෂ්පාදන දත්ත බලමින් සිටී.',
  'shell.viewingSampleBusinessData': 'ඔබ නියැදි ව්‍යාපාර දත්ත බලමින් සිටී.',
  'shell.aboutWorkspace': 'මෙම වැඩ අවකාශය ගැන',
  'shell.connectionInterrupted': 'සම්බන්ධතාවය බිඳ වැටී ඇත',
  'shell.localServerConnected': 'දේශීය සේවාදායකයට සම්බන්ධ වී ඇත',
  'shell.refreshData': 'දත්ත යාවත්කාලීන කරන්න',
  'shell.reportingPeriod': 'වාර්තා කාලසීමාව',
  'shell.lastDays': 'පසුගිය දින {days}',
  'shell.couldNotLoadWorkspace': 'වැඩ අවකාශය පූරණය කළ නොහැකි විය',
  'shell.retry': 'නැවත උත්සාහ කරන්න',
  'shell.helpDocumentation': 'උදව් සහ ලේඛන',
  'shell.dismissNotification': 'දැනුම්දීම වසන්න',
  'settings.language': 'අතුරුමුහුණතේ භාෂාව',
  'settings.languageScope': 'මෙම බ්‍රවුසරයේ මෙනුව සහ වැඩ අවකාශ පාලක සඳහා අදාළ වේ.',
} satisfies Record<MessageKey, string>;

const tamil = {
  'nav.WORKSPACE': 'பணியிடம்',
  'nav.MANUFACTURING': 'உற்பத்தி',
  'nav.BUSINESS': 'வணிகம்',
  'nav.favorites': 'பிடித்தவை',
  'shell.skipToContent': 'உள்ளடக்கத்துக்குச் செல்',
  'shell.mainNavigation': 'முதன்மை மெனு',
  'shell.quickNavigation': 'விரைவு மெனு',
  'shell.home': 'முகப்பு',
  'shell.more': 'மேலும்',
  'shell.allPages': 'எல்லாப் பக்கங்களும்',
  'shell.searchPages': 'பக்கங்களைத் தேடு',
  'shell.noMatchingPages': 'பொருந்தும் பக்கங்கள் இல்லை',
  'shell.openNavigation': 'மெனுவைத் திற',
  'shell.closeNavigation': 'மெனுவை மூடு',
  'shell.manufacturingWorkspace': 'உற்பத்திப் பணியிடம்',
  'shell.demoWorkspace': 'மாதிரிப் பணியிடம்',
  'shell.factoryWorkspace': 'தொழிற்சாலைப் பணியிடம்',
  'shell.businessWorkspace': 'வணிகப் பணியிடம்',
  'shell.exploreSampleData': 'மாதிரித் தரவுடன் பாருங்கள்',
  'shell.operationalWorkspace': 'உங்கள் செயல்பாட்டுப் பணியிடம்',
  'shell.administration': 'நிர்வாகம்',
  'shell.helpResources': 'உதவி மற்றும் வளங்கள்',
  'shell.connectionAttention': 'இணைப்பைச் சரிபார்க்கவும்',
  'shell.localDeployment': 'உள்ளூர் நிறுவல்',
  'shell.workspace': 'பணியிடம்',
  'shell.searchWorkspace': 'பணியிடத்தில் தேடு',
  'shell.searchAnything': 'தேடு…',
  'shell.useLightTheme': 'வெளிர் தோற்றம்',
  'shell.useDarkTheme': 'இருண்ட தோற்றம்',
  'shell.openProfile': 'சுயவிவர மெனுவைத் திற',
  'shell.signOut': 'வெளியேறு',
  'shell.toggleFavorite': 'பக்கத்தைப் பிடித்தவையில் சேர் அல்லது நீக்கு',
  'shell.materialShortages': 'பொருள் பற்றாக்குறை',
  'shell.export': 'ஏற்றுமதி',
  'shell.exportSnapshot': 'தரவுச் சுருக்கத்தை ஏற்றுமதி செய்',
  'shell.viewingSampleData': 'நீங்கள் மாதிரி உற்பத்தித் தரவைப் பார்க்கிறீர்கள்.',
  'shell.viewingSampleBusinessData': 'நீங்கள் மாதிரி வணிகத் தரவைப் பார்க்கிறீர்கள்.',
  'shell.aboutWorkspace': 'இந்தப் பணியிடம் பற்றி',
  'shell.connectionInterrupted': 'இணைப்பு துண்டிக்கப்பட்டது',
  'shell.localServerConnected': 'உள்ளூர் சேவையகம் இணைந்துள்ளது',
  'shell.refreshData': 'தரவைப் புதுப்பி',
  'shell.reportingPeriod': 'அறிக்கைக் காலம்',
  'shell.lastDays': 'கடந்த {days} நாட்கள்',
  'shell.couldNotLoadWorkspace': 'பணியிடத்தை ஏற்ற முடியவில்லை',
  'shell.retry': 'மீண்டும் முயல்',
  'shell.helpDocumentation': 'உதவி மற்றும் ஆவணங்கள்',
  'shell.dismissNotification': 'அறிவிப்பை மூடு',
  'settings.language': 'இடைமுக மொழி',
  'settings.languageScope': 'இந்த உலாவியில் மெனு மற்றும் பணியிடக் கட்டுப்பாடுகளுக்குப் பொருந்தும்.',
} satisfies Record<MessageKey, string>;

export const catalogs: Record<Locale, Partial<Record<MessageKey, string>>> = {
  'en-LK': english,
  'si-LK': sinhala,
  'ta-LK': tamil,
};

/**
 * V135 shop catalogs: the shop screens (sign-in, till, receipts, cakes, bake plan, waste, overview, notifications,
 * branches, wholesale) use their English wording as the key, so English needs no catalog and the code reads as
 * before. Sinhala and Tamil are one lazy chunk each (`shop/si`, `shop/ta`), loaded before the first render
 * (`main.tsx`) and when the language changes. Status codes (OPEN, READY, …) have their own map per language.
 */
export type TextKey = MessageKey | ShopText;
export type TextValues = Record<string, string | number>;
export type ShopCatalog = { text: Partial<Record<ShopText, string>>; status: Record<string, string> };

const shopCatalogs: Partial<Record<Locale, ShopCatalog>> = { 'en-LK': { text: {}, status: {} } };
const shopLoaders: Record<Exclude<Locale, 'en-LK'>, () => Promise<ShopCatalog>> = {
  'si-LK': () => import('./shop/si').then((m) => m.default),
  'ta-LK': () => import('./shop/ta').then((m) => m.default),
};

export const shopCatalogLoaded = (locale: Locale) => !!shopCatalogs[locale];

/** Loads the shop words of a language once (later calls share the first download). */
const pending = new Map<Locale, Promise<void>>();
export function loadShopCatalog(locale: Locale): Promise<void> {
  if (locale === 'en-LK' || shopCatalogs[locale]) return Promise.resolve();
  let load = pending.get(locale);
  if (!load) {
    load = shopLoaders[locale]().then(
      (catalog) => {
        shopCatalogs[locale] = catalog;
      },
      (error: unknown) => {
        pending.delete(locale);
        throw error;
      },
    );
    pending.set(locale, load);
  }
  return load;
}

/** Tests: called for every word a non-English screen shows in English because its language has no entry. */
let missingHandler: ((locale: Locale, key: string) => void) | null = null;
export function onMissingTranslation(handler: ((locale: Locale, key: string) => void) | null) {
  missingHandler = handler;
}

/** Fills `{name}` placeholders; an unknown placeholder stays as written. */
export function fillText(text: string, values?: TextValues): string {
  if (!values) return text;
  return text.replace(/\{(\w+)}/g, (match, name: string) => (name in values ? String(values[name]) : match));
}

export function translate(locale: string, key: TextKey, values?: TextValues): string {
  const resolved = resolveLocale(locale);
  const own =
    (catalogs[resolved] as Record<string, string | undefined>)[key] ??
    (shopCatalogs[resolved]?.text as Record<string, string | undefined> | undefined)?.[key];
  if (own === undefined && resolved !== 'en-LK') missingHandler?.(resolved, key);
  return fillText(own ?? (english as Record<string, string>)[key] ?? key, values);
}

/**
 * Text from data or a shared table (route headings, server labels) in the current language when the catalog has it,
 * otherwise `undefined`: such text may stay English (B6b screens) without counting as a missing translation.
 */
export function translateKnown(locale: string, text: string): string | undefined {
  const resolved = resolveLocale(locale);
  if (resolved === 'en-LK') return text;
  return (shopCatalogs[resolved]?.text as Record<string, string | undefined> | undefined)?.[text];
}

/** English for helpers called outside a screen (exports, tests); screens pass their own `t`. */
export const englishText = (key: TextKey, values?: TextValues) => translate('en-LK', key, values);

/**
 * A status code's words (`READY` → "ready" in English, "සූදානම්" in Sinhala). English keeps the badge's own
 * lower-case label; another language without the code falls back to it.
 */
export function translateStatus(locale: string, code: string): string {
  const english = code.replaceAll('_', ' ').toLowerCase();
  const resolved = resolveLocale(locale);
  if (resolved === 'en-LK' || !code) return english;
  const own = shopCatalogs[resolved]?.status[code.toUpperCase()];
  if (own === undefined) missingHandler?.(resolved, `status.${code}`);
  return own ?? english;
}
