import { createContext, useContext, useEffect, useState } from 'react';
import type { ReactNode } from 'react';
import { translate } from './catalog';
import type { MessageKey } from './catalog';
import { persistLocale, readLocale } from './locale';
import type { Locale } from './locale';

type LocalePreference = {
  locale: Locale;
  setLocale: (locale: Locale) => void;
  t: (message: MessageKey) => string;
};

const LocaleContext = createContext<LocalePreference | null>(null);

export function LocaleProvider({ children }: { children: ReactNode }) {
  const [locale, setLocale] = useState(readLocale);
  useEffect(() => {
    document.documentElement.lang = locale;
    persistLocale(locale);
  }, [locale]);

  return (
    <LocaleContext.Provider value={{ locale, setLocale, t: (key) => translate(locale, key) }}>
      {children}
    </LocaleContext.Provider>
  );
}

export function useLocale(): LocalePreference {
  const preference = useContext(LocaleContext);
  if (!preference) throw new Error('LocaleProvider is required');
  return preference;
}
