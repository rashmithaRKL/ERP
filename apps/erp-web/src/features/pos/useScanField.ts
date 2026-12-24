import { useCallback, useEffect, useRef } from 'react';
import type { KeyboardEvent } from 'react';
import { ScanBurst, WEDGE_DEFAULTS } from './scanner';

/**
 * The `onKeyDown` of a field that takes barcodes (Add product, Products search) for scanners that end a code with Tab
 * or with nothing: a Tab right after a scanner burst stays in the field and `onScan` gets the field's value; a burst
 * followed by a pause does the same. Enter is left to the field's own handler (it already treats Enter as a scan).
 */
export function useScanField(onScan: (value: string) => void) {
  const latest = useRef(onScan);
  const state = useRef({ burst: new ScanBurst(), timer: 0 });
  useEffect(() => {
    latest.current = onScan;
  });
  useEffect(() => () => window.clearTimeout(state.current.timer), []);
  return useCallback((event: KeyboardEvent<HTMLInputElement>) => {
    const { burst } = state.current;
    const input = event.currentTarget;
    window.clearTimeout(state.current.timer);
    if (event.ctrlKey || event.altKey || event.metaKey) {
      burst.reset();
      return;
    }
    if (event.key === 'Enter') {
      burst.reset();
      return;
    }
    if (burst.key(event.key, event.timeStamp || performance.now(), event.repeat)) {
      event.preventDefault();
      latest.current(input.value);
      return;
    }
    state.current.timer = window.setTimeout(() => {
      if (burst.idle(performance.now()) && input.isConnected) latest.current(input.value);
    }, WEDGE_DEFAULTS.enterGap + 15);
  }, []);
}
