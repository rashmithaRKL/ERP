import type { Raster } from './raster';

// A separate loopback tab can talk to local hardware without opening the ERP website's CSP to local services.
const origin = 'http://127.0.0.1:17936';
let helper: Window | null = null;

export function pairNetwork(savedId?: string): Promise<string> {
  helper = window.open(
    origin + '/?pair=' + Date.now() + (savedId ? '#' + encodeURIComponent(savedId) : ''),
    'dexlanka-printer',
    'popup,width=520,height=680',
  );
  const tab = helper;
  if (!tab) throw new Error('Allow the local printer window and try again.');
  return new Promise((resolve, reject) => {
    function finish() {
      window.removeEventListener('message', receive);
      clearInterval(timer);
    }
    function receive(e: MessageEvent) {
      if (
        e.origin !== origin ||
        e.source !== tab ||
        e.data?.type !== 'printer-ready' ||
        typeof e.data.id !== 'string'
      )
        return;
      finish();
      resolve(e.data.id);
    }
    window.addEventListener('message', receive);
    const end = Date.now() + 120000;
    const timer = setInterval(() => {
      if (tab.closed || Date.now() > end) {
        finish();
        reject(new Error('Start the DexLanka printer helper on this computer and connect again.'));
      }
    }, 500);
  });
}

// A reload loses the Window reference. Only the paired loopback tab can announce the saved printer.
function reconnect(id: string): Promise<Window | null> {
  return new Promise((resolve) => {
    const finish = (tab: Window | null) => {
      clearTimeout(timer);
      window.removeEventListener('message', listen);
      resolve(tab);
    };
    const listen = (e: MessageEvent) => {
      if (
        e.origin === origin &&
        e.data?.type === 'printer-online' &&
        e.data.id === id &&
        e.source &&
        'closed' in e.source
      ) {
        helper = e.source;
        finish(helper);
      }
    };
    const timer = setTimeout(() => finish(null), 2500);
    window.addEventListener('message', listen);
  });
}

export async function sendNetwork(id: string, { width, pixels }: Raster): Promise<void> {
  const tab = helper && !helper.closed ? helper : await reconnect(id);
  if (!tab || tab.closed) throw new Error('Open Printer and reconnect to the local network helper.');
  return new Promise((resolve, reject) => {
    const channel = new MessageChannel();
    const timer = setTimeout(() => {
      channel.port1.close();
      reject(new Error('Printer reply timed out. Check the paper before retrying.'));
    }, 20000);
    channel.port1.onmessage = ({ data }) => {
      clearTimeout(timer);
      channel.port1.close();
      if (data === 'sent') resolve();
      else reject(new Error('Network print failed. Check the printer and paper before retrying.'));
    };
    tab.postMessage({ type: 'receipt', id, width, pixels }, origin, [channel.port2]);
  });
}
