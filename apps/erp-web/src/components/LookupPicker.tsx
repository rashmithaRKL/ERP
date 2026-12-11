import { useEffect, useId, useLayoutEffect, useMemo, useRef, useState } from 'react';
import type { CSSProperties, KeyboardEvent } from 'react';
import { useInfiniteQuery, useQuery, useQueryClient } from '@tanstack/react-query';
import { ChevronDown, LoaderCircle } from 'lucide-react';
import type { Row } from '../lib/api';
import { debounce, lookupIdOptions, lookupLabel, lookupPageOptions, pickerKey, pickerStatus } from './lookup';
import type { LookupFilter, LookupKind, PickerNav } from './lookup';
import './LookupPicker.css';

export type LookupPickerProps = {
  kind: LookupKind;
  /** Accessible name of the input (the visible label is the caller's; the list is not part of the name). */
  label: string;
  /** Selected id, controlled. Leave undefined and use `defaultValue` inside an uncontrolled `FormData` form. */
  value?: string;
  defaultValue?: string;
  onChange?: (id: string, row: Row | undefined) => void;
  /** Name of the hidden input that carries the id in a `FormData` form. */
  name?: string;
  filter?: LookupFilter;
  /** Rows already loaded (for example `/api/state`): a selected id among them needs no request. */
  known?: Row[];
  /** Hides rows the server returned (client-side refinement, for example ids already used). */
  exclude?: (row: Row) => boolean;
  /** Text of a row; default: partners by name, items as `name · SKU`, inactive records marked. */
  format?: (row: Row) => string;
  /** When set, the first choice clears the selection (list filters: "All suppliers"). */
  emptyLabel?: string;
  placeholder?: string;
  required?: boolean;
  disabled?: boolean;
  /** Plural noun for the status line ("customers"); defaults to partners or items. */
  noun?: string;
  /** Called with the row of a selected id that was looked up by id (a record not on the first page). */
  onResolve?: (row: Row) => void;
  /** Keys the picker does not use (for example Enter while the list is closed) go here. */
  onKeyDown?: (e: KeyboardEvent<HTMLInputElement>) => void;
  /** Extra attributes for the input (`data-*` hooks of the caller's keyboard navigation). */
  inputProps?: Record<string, string | number | undefined>;
  className?: string;
};

/**
 * EP-1e: one partner or item by id: from `known` rows when it is among them (for example `/api/state`, capped at 250
 * rows), otherwise looked up on the server (the same cache as the picker's selected value).
 */
export function useLookupRow(kind: LookupKind, id: string | undefined, known?: Row[]): Row | undefined {
  const local = id ? known?.find((r) => r.id === id) : undefined;
  const remote = useQuery({
    ...lookupIdOptions(kind, id ?? ''),
    enabled: !!id && !local,
  });
  return local ?? remote.data ?? undefined;
}

/**
 * EP-1e: the one picker for customers, suppliers and items. It searches the server (`GET /api/lookups/**`) as the user
 * types (debounced), pages through every record of the workspace (scroll or ↓ to the end loads the next page) and shows
 * a selected record even when it is not on the first page. WAI-ARIA combobox: ↓/↑ open and move, Home/End, Enter
 * picks, Escape closes and restores the selection, Tab leaves. Inside a `FormData` form give it a `name`; a `required`
 * picker refuses to submit without a pick.
 */
export function LookupPicker({
  kind,
  label,
  value,
  defaultValue = '',
  onChange,
  name,
  filter = {},
  known,
  exclude,
  format,
  emptyLabel,
  placeholder,
  required,
  disabled,
  noun = kind,
  onResolve,
  onKeyDown,
  inputProps,
  className,
}: LookupPickerProps) {
  const uid = useId();
  const listId = `${uid}-list`;
  const optionId = (i: number) => `${uid}-opt-${i}`;
  const input = useRef<HTMLInputElement>(null);
  const queryClient = useQueryClient();
  const [own, setOwn] = useState(defaultValue);
  const selected = value ?? own;
  const [typed, setTyped] = useState<string | null>(null);
  const [q, setQ] = useState('');
  const [nav, setNav] = useState<PickerNav>({ open: false, active: -1 });
  const search = useMemo(() => debounce<string>(setQ), []);
  useEffect(() => search.cancel, [search]);

  const text = (row: Row) => (format ? format(row) : lookupLabel(kind, row));
  const knownRow = known?.find((r) => r.id === selected);
  const resolved = useQuery({
    ...lookupIdOptions(kind, selected),
    enabled: !!selected && !knownRow,
  });
  const selectedRow = knownRow ?? resolved.data;
  useEffect(() => {
    if (!knownRow && selectedRow) onResolve?.(selectedRow);
    // Only when the lookup by id answers.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [resolved.data]);

  const waiting = typed !== null && typed.trim() !== q;
  const pages = useInfiniteQuery({
    ...lookupPageOptions(kind, q, filter),
    enabled: nav.open && !disabled && !waiting,
  });
  const rows = waiting ? [] : (pages.data?.pages.flatMap((p) => p.items) ?? []).filter((r) => !exclude?.(r));
  const options: { id: string; label: string; row?: Row }[] = [
    ...(emptyLabel ? [{ id: '', label: emptyLabel }] : []),
    ...rows.map((row) => ({ id: row.id, label: text(row), row })),
  ];
  const hasMore = !waiting && !!pages.hasNextPage;
  const more = () => {
    if (hasMore && !pages.isFetchingNextPage) void pages.fetchNextPage({ cancelRefetch: false });
  };

  const shown =
    typed ??
    (selected
      ? selectedRow
        ? text(selectedRow)
        : resolved.isPending
          ? 'Loading…'
          : 'Unavailable record'
      : '');
  const missing = required && !selected;
  useEffect(() => {
    input.current?.setCustomValidity(missing ? `Select ${label.toLowerCase()}` : '');
  }, [missing, label]);
  useEffect(() => {
    if (nav.open && nav.active >= 0)
      document.getElementById(optionId(nav.active))?.scrollIntoView?.({ block: 'nearest' });
    // optionId is derived from the stable useId value.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [nav]);

  // The popup is fixed to the viewport so dialogs and line-editor rows (overflow: hidden) do not clip it; it opens
  // above the input when there is more room there.
  const [place, setPlace] = useState<CSSProperties>();
  useLayoutEffect(() => {
    if (!nav.open) return;
    const update = () => {
      const r = input.current?.getBoundingClientRect();
      if (!r) return;
      const width = Math.min(Math.max(r.width, 220), window.innerWidth - 16);
      const left = Math.max(8, Math.min(r.left, window.innerWidth - width - 8));
      const below = window.innerHeight - r.bottom;
      const up = below < 240 && r.top > below;
      setPlace({
        position: 'fixed',
        left,
        width,
        right: 'auto',
        ...(up
          ? { top: 'auto', bottom: window.innerHeight - r.top + 4 }
          : { top: r.bottom + 4, bottom: 'auto' }),
      });
    };
    update();
    window.addEventListener('resize', update);
    window.addEventListener('scroll', update, true);
    return () => {
      window.removeEventListener('resize', update);
      window.removeEventListener('scroll', update, true);
    };
  }, [nav.open]);

  function choose(id: string, row?: Row) {
    if (row) queryClient.setQueryData(lookupIdOptions(kind, id).queryKey, row);
    if (value === undefined) setOwn(id);
    close();
    if (id !== selected) onChange?.(id, row);
  }
  function close() {
    search.cancel();
    setQ('');
    setTyped(null);
    setNav({ open: false, active: -1 });
  }
  function key(e: KeyboardEvent<HTMLInputElement>) {
    const result = pickerKey(nav, e.key, options.length, hasMore);
    if (result.handled) {
      e.preventDefault();
      // Escape closes the list, not the dialog around it.
      e.stopPropagation();
    }
    if (result.effect === 'select') {
      const option = options[nav.active];
      choose(option.id, option.row);
      return;
    }
    if (result.effect === 'close') close();
    else setNav(result.nav);
    if (result.effect === 'more') more();
    if (!result.handled && result.effect !== 'close') onKeyDown?.(e);
  }

  const status = pickerStatus({
    pending: waiting || pages.isPending || pages.isFetching,
    error: !waiting && pages.isError,
    count: rows.length,
    hasMore,
    q,
    noun,
  });
  return (
    <div
      className={`lookup-picker ${nav.open ? 'open' : ''} ${className ?? ''}`}
      onBlur={(e) => {
        if (!e.currentTarget.contains(e.relatedTarget as Node | null)) close();
      }}
    >
      <input
        {...inputProps}
        ref={input}
        role="combobox"
        aria-label={label}
        aria-expanded={nav.open}
        aria-controls={nav.open ? listId : undefined}
        aria-autocomplete="list"
        aria-activedescendant={nav.open && nav.active >= 0 ? optionId(nav.active) : undefined}
        aria-busy={waiting || pages.isFetching || resolved.isFetching || undefined}
        autoComplete="off"
        spellCheck={false}
        required={required}
        disabled={disabled}
        placeholder={placeholder ?? (emptyLabel || `Search ${noun}…`)}
        value={shown}
        onFocus={(e) => e.currentTarget.select()}
        onClick={() => {
          if (!nav.open) setNav({ open: true, active: -1 });
        }}
        onChange={(e) => {
          setTyped(e.target.value);
          search(e.target.value.trim());
          setNav({ open: true, active: -1 });
        }}
        onKeyDown={key}
      />
      <span className="lookup-icon" aria-hidden="true">
        {pages.isFetching || resolved.isFetching ? (
          <LoaderCircle className="spin" size={14} />
        ) : (
          <ChevronDown size={14} />
        )}
      </span>
      {name && <input type="hidden" name={name} value={selected} disabled={disabled} />}
      {nav.open && (
        <div className="lookup-popup" style={place}>
          <ul
            id={listId}
            role="listbox"
            aria-label={label}
            className="lookup-list"
            onScroll={(e) => {
              const el = e.currentTarget;
              if (el.scrollTop + el.clientHeight >= el.scrollHeight - 40) more();
            }}
          >
            {options.map((o, i) => (
              <li
                key={o.id || 'none'}
                id={optionId(i)}
                role="option"
                aria-selected={o.id === selected}
                className={`${i === nav.active ? 'active' : ''} ${o.row?.active === false ? 'inactive' : ''}`}
                onMouseDown={(e) => e.preventDefault()}
                onClick={(e) => {
                  // Inside a <label>, the click would otherwise be forwarded to the input and reopen the list.
                  e.preventDefault();
                  choose(o.id, o.row);
                }}
              >
                {o.label}
              </li>
            ))}
          </ul>
          <p className="lookup-status" role="status" aria-live="polite">
            {pages.isFetchingNextPage ? `Loading more ${noun}…` : status}
          </p>
          {hasMore && (
            <button
              type="button"
              tabIndex={-1}
              className="lookup-more"
              onMouseDown={(e) => e.preventDefault()}
              onClick={more}
              disabled={pages.isFetchingNextPage}
            >
              Show more
            </button>
          )}
        </div>
      )}
    </div>
  );
}
