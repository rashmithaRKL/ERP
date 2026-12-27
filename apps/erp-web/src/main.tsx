// Feature styles first, in the order the eager bundle used, then the global styles that may override them. Pages
// are lazy chunks; importing their CSS here keeps it in the entry stylesheet with an unchanged cascade (no late CSS
// chunk overriding styles.css, no unstyled flash on first navigation).
import './features/boms/boms.css';
import './features/products/products.css';
import './features/inventory/inventory.css';
import './features/sales/sales.css';
import './features/purchasing/purchasing.css';
import './features/sourcing/sourcing.css';
import './components/LineItemsEditor.css';
import './features/routings/routings.css';
import './features/licensing/licensing.css';
import './features/offline/offlineOutbox.css';
import './features/operator/operator.css';
import './features/activation/activation.css';
import './features/subscription/subscription.css';
import React from 'react';
import ReactDOM from 'react-dom/client';
import { BrowserRouter } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import App from './app/App';
import { startPlatform } from './app/platform';
import { registerShellWorker } from './app/serviceWorker/register';
import { UpdatePrompt } from './app/serviceWorker/UpdatePrompt';
import { loadShopCatalog } from './features/i18n/catalog';
import { LocaleProvider } from './features/i18n/LocaleProvider';
import { readLocale } from './features/i18n/locale';
import { MotionProvider } from './motion/motion';
import '@fontsource-variable/dm-sans';
import '@fontsource-variable/manrope';
import './styles.css';
import './features/i18n/i18n.css';
import './motion/motion.css';
import './features/audit/audit.css';
import './app/adaptiveWorkspace.css';
import './app/native/native-common.css';
import './app/native/native-ios.css';
import './app/native/native-android.css';
startPlatform();
// V123: the app shell opens without a network (production builds; the dev server keeps hot reload).
if (import.meta.env.PROD) registerShellWorker();
const client = new QueryClient({
  defaultOptions: { queries: { staleTime: 15000, retry: 1, refetchOnWindowFocus: false } },
});
const render = () =>
  ReactDOM.createRoot(document.getElementById('root')!).render(
    <React.StrictMode>
      <QueryClientProvider client={client}>
        <BrowserRouter>
          <MotionProvider>
            <LocaleProvider>
              <App />
              <UpdatePrompt />
            </LocaleProvider>
          </MotionProvider>
        </BrowserRouter>
      </QueryClientProvider>
    </React.StrictMode>,
  );
// V135: a device set to Sinhala or Tamil opens in it (its words are a lazy chunk); give up waiting after 2 s.
Promise.race([loadShopCatalog(readLocale()), new Promise((done) => setTimeout(done, 2000))])
  .catch(() => undefined)
  .finally(render);
