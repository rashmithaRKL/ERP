import { useEffect, useState } from 'react';
import { LoaderCircle } from 'lucide-react';
import { loadShop, loadStatus, payOnline, reportTransfer, respond } from '../features/cakePortal/api';
import type { ShopPage, ShopRef, StatusPage, Submitted } from '../features/cakePortal/api';
import { CakeBuilder, PortalFrame, SentView, translator } from '../features/cakePortal/CakeBuilder';
import { StatusView } from '../features/cakePortal/CakeStatus';
import { isStatusPath, parseSlug, parseToken } from '../features/cakePortal/paths';
import { browserLanguage, isLanguage } from '../features/cakePortal/strings';
import type { Language } from '../features/cakePortal/strings';

function initialLanguage(fallback?: string): Language {
  const asked = new URLSearchParams(window.location.search).get('lang');
  if (isLanguage(asked)) return asked;
  if (isLanguage(fallback)) return fallback;
  return browserLanguage(navigator.languages);
}

/**
 * V131 the shop's online cake order page and the customer's status page, outside any session. The shop is named by
 * its slug in the path or by the share-link token in the fragment; the status page by the request's token in the
 * fragment (fragments never reach a server log). Only what the token opens is shown.
 */
export default function CakePortalPage() {
  const pathname = window.location.pathname;
  if (isStatusPath(pathname)) return <StatusScreen />;
  const slug = parseSlug(pathname);
  const token = slug ? null : parseToken(window.location.hash);
  return <OrderScreen shop={slug ? { slug } : token ? { token } : null} />;
}

function OrderScreen({ shop }: { shop: ShopRef | null }) {
  const [language, setLanguage] = useState<Language>(() => initialLanguage());
  const [page, setPage] = useState<ShopPage | null>(null);
  const [error, setError] = useState(shop ? '' : 'missing');
  const [sent, setSent] = useState<Submitted | null>(null);
  const [attempt, setAttempt] = useState(0);
  const t = translator(language);

  useEffect(() => {
    if (!shop) return;
    const controller = new AbortController();
    loadShop(shop, controller.signal).then(
      (next) => {
        setPage(next);
        setError('');
      },
      (e: Error & { status?: number }) =>
        !controller.signal.aborted && setError(e.status === 404 ? 'missing' : e.message),
    );
    return () => controller.abort();
  }, [shop?.slug, shop?.token, attempt]);
  useEffect(() => {
    if (page) document.title = page.shop.name;
  }, [page]);

  return (
    <PortalFrame shop={page?.shop ?? null} language={language} onLanguage={setLanguage}>
      {error && <p role="alert">{error === 'missing' ? t('notFound') : error}</p>}
      {!error && !page && (
        <p role="status">
          <LoaderCircle className="spin" size={16} aria-hidden="true" /> {t('opening')}
        </p>
      )}
      {page?.shop.intro && !sent && <p className="cake-intro">{page.shop.intro}</p>}
      {page && shop && !sent && (
        <CakeBuilder
          page={page}
          shop={shop}
          language={language}
          onSent={setSent}
          onStale={() => setAttempt((n) => n + 1)}
        />
      )}
      {sent && <SentView sent={sent} t={t} />}
    </PortalFrame>
  );
}

function StatusScreen() {
  const [token] = useState(() => parseToken(window.location.hash));
  const [language, setLanguage] = useState<Language | null>(() => {
    const asked = new URLSearchParams(window.location.search).get('lang');
    return isLanguage(asked) ? asked : null;
  });
  const [view, setView] = useState<StatusPage | null>(null);
  const [error, setError] = useState(token ? '' : 'missing');
  const [busy, setBusy] = useState('');
  const [attempt, setAttempt] = useState(0);
  const shown: Language = language ?? initialLanguage(view?.language);
  const t = translator(shown);

  useEffect(() => {
    if (!token) return;
    const controller = new AbortController();
    loadStatus(token, controller.signal).then(
      (next) => {
        setView(next);
        setError('');
      },
      (e: Error & { status?: number }) =>
        !controller.signal.aborted && setError(e.status === 404 ? 'missing' : e.message),
    );
    return () => controller.abort();
  }, [token, attempt]);
  useEffect(() => {
    if (view) document.title = `${view.shop.name} · ${view.number}`;
  }, [view]);

  async function act(name: string, work: () => Promise<unknown>) {
    setBusy(name);
    setError('');
    try {
      await work();
      setAttempt((n) => n + 1);
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy('');
    }
  }

  return (
    <PortalFrame shop={view?.shop ?? null} language={shown} onLanguage={setLanguage}>
      {error && <p role="alert">{error === 'missing' ? t('statusNotFound') : error}</p>}
      {!error && !view && (
        <p role="status">
          <LoaderCircle className="spin" size={16} aria-hidden="true" /> {t('statusOpening')}
        </p>
      )}
      {view && token && (
        <StatusView
          view={view}
          t={t}
          language={shown}
          actions={{
            busy,
            onRespond: (accept) => void act(accept ? 'accept' : 'reject', () => respond(token, accept)),
            onPay: () =>
              void act('pay', async () => {
                const link = await payOnline(token);
                window.location.assign(link.link);
              }),
            onTransfer: (reference) => void act('transfer', () => reportTransfer(token, reference)),
          }}
        />
      )}
    </PortalFrame>
  );
}
