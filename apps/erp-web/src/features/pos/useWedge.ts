import { useEffect, useRef } from 'react';
import type { RefObject } from 'react';
import { Wedge, WEDGE_DEFAULTS } from './scanner';
import type { KeyTarget, WedgeAction } from './scanner';

/** Whether an element takes typed text. */
function editable(element: Element | null): element is HTMLInputElement | HTMLTextAreaElement {
  if (element instanceof HTMLTextAreaElement) return !element.readOnly && !element.disabled;
  if (!(element instanceof HTMLInputElement))
    return (element as HTMLElement | null)?.isContentEditable === true;
  const nonText = ['button', 'checkbox', 'radio', 'submit', 'reset', 'file', 'range', 'color', 'image'];
  return !nonText.includes(element.type) && !element.readOnly && !element.disabled;
}

/** Puts back a React-controlled field's value (the native setter plus an input event, so React sees it). */
function restoreValue(element: HTMLInputElement | HTMLTextAreaElement, value: string) {
  const proto =
    element instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(proto, 'value')?.set?.call(element, value);
  element.dispatchEvent(new Event('input', { bubbles: true }));
}

/**
 * Listens for keyboard-wedge scans anywhere on the sale screen (capture phase, before any field or button reacts),
 * whether the scanner ends a code with Enter, Tab or nothing (a pause).
 * `onScan` gets a scan made with focus outside the search field; `onBlocked` one made while a dialog is open (it never
 * reaches the dialog); `onType` gets keys a person typed with focus on a tile or button, for the search field. Fields
 * marked `data-pos-scan` (the scale-label field) take scans themselves.
 */
export function useWedge({
  enabled,
  searchInput,
  onScan,
  onBlocked,
  onType,
}: {
  enabled: boolean;
  searchInput: RefObject<HTMLInputElement | null>;
  onScan: (code: string) => void;
  onBlocked: (code: string) => void;
  onType: (text: string) => void;
}) {
  const handlers = useRef({ enabled, onScan, onBlocked, onType });
  useEffect(() => {
    handlers.current = { enabled, onScan, onBlocked, onType };
  });
  useEffect(() => {
    const wedge = new Wedge();
    let before: { element: HTMLInputElement | HTMLTextAreaElement; value: string } | null = null;
    let timer = 0;
    let idleTimer = 0;
    const finish = (action: WedgeAction) => {
      window.clearTimeout(timer);
      window.clearTimeout(idleTimer);
      if (action.kind === 'submit') {
        searchInput.current?.form?.requestSubmit();
        return;
      }
      if (action.kind !== 'scan' && action.kind !== 'blocked') return;
      if (action.restore && before?.element.isConnected) restoreValue(before.element, before.value);
      before = null;
      if (action.kind === 'scan') handlers.current.onScan(action.code);
      else handlers.current.onBlocked(action.code);
    };
    const listener = (event: KeyboardEvent) => {
      if (!handlers.current.enabled || event.isComposing) return;
      const element = event.target instanceof Element ? event.target : null;
      const inDialog = !!document.querySelector('dialog[open]');
      const target: KeyTarget = element?.closest('[data-pos-scan]')
        ? 'accepts-scan'
        : element === searchInput.current
          ? 'search'
          : editable(element)
            ? 'editable'
            : 'other';
      const action = wedge.key({
        key: event.key,
        time: event.timeStamp || performance.now(),
        target,
        inDialog,
        modifier: event.ctrlKey || event.altKey || event.metaKey,
        repeat: event.repeat,
      });
      // A scanner that sends no suffix: the pause after its burst completes the scan.
      window.clearTimeout(idleTimer);
      idleTimer = window.setTimeout(() => {
        const done = wedge.idle(performance.now());
        if (done) finish(done);
      }, WEDGE_DEFAULTS.enterGap + 15);
      if (action.kind === 'pass') {
        if (action.start)
          before =
            target === 'editable' && editable(element)
              ? { element: element as HTMLInputElement, value: (element as HTMLInputElement).value }
              : null;
        return;
      }
      event.preventDefault();
      event.stopPropagation();
      if (action.kind === 'hold') {
        window.clearTimeout(timer);
        timer = window.setTimeout(() => {
          const typed = wedge.flush(performance.now());
          if (typed) handlers.current.onType(typed);
        }, WEDGE_DEFAULTS.maxGap + 15);
        return;
      }
      finish(action);
    };
    window.addEventListener('keydown', listener, true);
    return () => {
      window.clearTimeout(timer);
      window.clearTimeout(idleTimer);
      window.removeEventListener('keydown', listener, true);
    };
  }, [searchInput]);
}
