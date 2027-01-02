import { useState } from 'react';
import { Download, Printer as PrinterIcon } from 'lucide-react';
import { Overlay } from '../../../components';
import { receiptPrinterTestHtml } from '../receipt';
import { available, choose, names, type Kind, type Target } from './devices';
import { directPrint, preference, savePrinter, type Printer } from './printing';

export function PrinterButton() {
  const [open, setOpen] = useState(false);
  return (
    <>
      <button type="button" className="button secondary small" onClick={() => setOpen(true)}>
        <PrinterIcon size={15} aria-hidden /> Printer
      </button>
      {open && <PrinterSetup close={() => setOpen(false)} />}
    </>
  );
}

function PrinterSetup({ close }: { close: () => void }) {
  const [saved] = useState(preference);
  const [paper, setPaper] = useState<58 | 80>(saved?.paper ?? 80);
  const [target, setTarget] = useState<Target | null>(saved);
  const [busy, setBusy] = useState('');
  const [error, setError] = useState('');
  const [tested, setTested] = useState(false);
  const choosing = 'Choose the printer in the new window…';
  async function run(message: string, action: () => Promise<void>) {
    setError('');
    setBusy(message);
    setTested(false);
    try {
      await action();
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Could not connect to this printer.');
    } finally {
      setBusy('');
    }
  }
  function save(p: Printer | null) {
    try {
      savePrinter(p);
      close();
    } catch (e) {
      setError((e as Error).message);
    }
  }
  return (
    <Overlay title="Receipt printer" onClose={() => (!busy || busy === choosing) && close()}>
      <div className="pos-form">
        <p>
          On this till ·{' '}
          <strong>{saved ? names[saved.kind] + ' · ' + saved.paper + ' mm' : 'System print dialog'}</strong>
        </p>
        <p>
          Printer bridge prints over USB, Bluetooth or the network without a printer driver. Select only a
          printer you recognise.
        </p>
        <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
          {(['network', 'usb', 'ble', 'serial'] as Kind[]).map((kind) => (
            <button
              key={kind}
              type="button"
              disabled={!!busy || !available(kind)}
              className={'button small ' + (kind === target?.kind ? 'primary' : 'secondary')}
              onClick={() =>
                void run(choosing, async () => {
                  const chosen = await choose(kind, saved?.kind === kind ? saved.id : undefined);
                  setTarget(chosen);
                  if (saved && saved.kind === kind && saved.id === chosen.id && saved.paper === paper)
                    close();
                })
              }
            >
              {names[kind]}
            </button>
          ))}
        </div>
        <p>
          <a
            className="button secondary small"
            href="/downloads/DexLanka-Printer-Bridge-windows.zip"
            download="DexLanka-Printer-Bridge-windows.zip"
          >
            <Download size={15} aria-hidden /> Download printer bridge for Windows
          </a>
        </p>
        <p className="muted">
          First time on this computer: download the bridge, unzip it and start DexLanka-Printer. Then choose
          Printer bridge. Keep both of its windows open. Pair a Bluetooth printer in your computer settings
          first. The browser options work without the helper, but Windows often blocks them for USB.
          Unavailable options are greyed out.
        </p>
        <label>
          Paper width
          <select
            value={paper}
            disabled={!!busy}
            onChange={(e) => {
              setPaper(e.target.value === '58' ? 58 : 80);
              setTested(false);
            }}
          >
            <option value="80">80 mm</option>
            <option value="58">58 mm</option>
          </select>
        </label>
        {target && (
          <button
            type="button"
            className="button secondary"
            disabled={!!busy}
            onClick={() =>
              void run('Sending test slip…', async () => {
                await directPrint(
                  { ...target, paper },
                  receiptPrinterTestHtml('DexLanka · ' + names[target.kind], paper),
                );
                setTested(true);
              })
            }
          >
            Print test slip · {names[target.kind]}
          </button>
        )}
        {busy && <p role="status">{busy}</p>}
        {error && (
          <p role="alert" className="form-error">
            {error}
          </p>
        )}
        {tested && (
          <p role="status">
            Check both ends of the ruler and the text on the slip. Save only if they printed correctly.
          </p>
        )}
        <p className="muted">
          This setting applies to everyone using this browser on this till. If the printer cannot be
          identified after reopening, select it again.
        </p>
      </div>
      <div className="dialog-footer">
        <button type="button" className="button secondary" disabled={!!busy} onClick={() => save(null)}>
          Use system dialog
        </button>
        <button
          type="button"
          className="button primary"
          disabled={!target || !tested || !!busy}
          onClick={() => target && save({ ...target, paper })}
        >
          Printed correctly · Save
        </button>
      </div>
    </Overlay>
  );
}
