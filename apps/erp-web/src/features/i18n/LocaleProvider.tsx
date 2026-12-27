import { createContext, useCallback, useContext, useEffect, useMemo, useState } from 'react';
import type { ReactNode } from 'react';
import { loadShopCatalog, shopCatalogLoaded, translate, translateKnown, translateStatus } from './catalog';
import type { TextKey, TextValues } from './catalog';
import { persistLocale, readLocale } from './locale';
import type { Locale } from './locale';

export type Translate = (key: TextKey, values?: TextValues) => string;

type LocalePreference = {
  locale: Locale;
  setLocale: (locale: Locale) => void;
  /** The words of `key` in the current language, `{name}` placeholders filled from `values`. */
  t: Translate;
  /** A status code's words (READY, OPEN, …), as badges show them. */
  status: (code: unknown) => string;
  /** Text that may have no translation yet (back-office route headings): its words when known, else `undefined`. */
  known: (text: string) => string | undefined;
};

const LocaleContext = createContext<LocalePreference | null>(null);

function preference(locale: Locale, setLocale: (locale: Locale) => void): LocalePreference {
  return {
    locale,
    setLocale,
    t: (key, values) => translate(locale, key, values),
    status: (code) => translateStatus(locale, code == null ? '' : String(code)),
    known: (text) => translateKnown(locale, text),
  };
}

/** Outside a provider (unit tests of a single component) the screens read English. */
const ENGLISH = preference('en-LK', () => undefined);

/**
 * The interface language, remembered per device. V135: Sinhala and Tamil words load on demand; until they arrive the
 * previous language stays on screen. `locale` fixes the language (tests, a sign-in preview) instead of the device's.
 */
export function LocaleProvider({ children, locale: fixed }: { children: ReactNode; locale?: Locale }) {
  const [chosen, setChosen] = useState<Locale>(() => fixed ?? readLocale());
  const [shown, setShown] = useState<Locale>(() => (shopCatalogLoaded(chosen) ? chosen : 'en-LK'));
  useEffect(() => {
    if (fixed) setChosen(fixed);
  }, [fixed]);
  useEffect(() => {
    if (!fixed) persistLocale(chosen);
    let live = true;
    loadShopCatalog(chosen).then(
      () => live && setShown(chosen),
      // Offline before the words were ever downloaded: show the language's built-in words, English elsewhere.
      () => live && setShown(chosen),
    );
    return () => {
      live = false;
    };
  }, [chosen, fixed]);
  useEffect(() => {
    document.documentElement.lang = shown;
  }, [shown]);
  const setLocale = useCallback((next: Locale) => setChosen(next), []);
  const value = useMemo(() => preference(shown, setLocale), [shown, setLocale]);
  return <LocaleContext.Provider value={value}>{children}</LocaleContext.Provider>;
}

export function useLocale(): LocalePreference {
  return useContext(LocaleContext) ?? ENGLISH;
}
