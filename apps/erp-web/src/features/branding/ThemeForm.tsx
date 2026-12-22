import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { useQuery } from '@tanstack/react-query';
import { request } from '../../lib/api';
import { newRequestKey } from '../../lib/idempotency';
import {
  defaultColors,
  fontScaleRange,
  radiusRange,
  resolvedColors,
  sanitizeTheme,
  themeColors,
  themeDefaults,
  themeDensities,
  themeFonts,
  themeNavigation,
  themeSignInLayouts,
} from './themeTokens';
import type { ThemeColor, ThemeMode, ThemeTokens } from './themeTokens';
import './branding.css';

export type ContrastWarning = {
  mode: ThemeMode;
  foreground: ThemeColor;
  background: ThemeColor;
  ratio: number;
  minimum: number;
  blocking?: boolean;
};
type ThemeResponse = { tokens: ThemeTokens; revision: number; warnings: ContrastWarning[] };

export const colorLabels: Record<ThemeColor, string> = {
  background: 'Page background',
  surface: 'Panels',
  soft: 'Soft fill',
  border: 'Borders',
  text: 'Text',
  heading: 'Headings',
  muted: 'Muted text',
  secondary: 'Secondary text',
  focus: 'Focus ring',
  success: 'Success',
  warning: 'Warning',
  danger: 'Danger',
  info: 'Information',
  sidebar: 'Navigation background',
  sidebarText: 'Navigation text',
};
const fontLabels = {
  DM_SANS: 'DM Sans',
  MANROPE: 'Manrope',
  SYSTEM: 'System interface font',
  HUMANIST: 'Humanist sans-serif',
  SERIF: 'Serif',
};
const optionLabels: Record<string, string> = {
  COMPACT: 'Compact',
  COMFORTABLE: 'Comfortable (default)',
  SPACIOUS: 'Spacious',
  DARK: 'Dark sidebar (default)',
  LIGHT: 'Light sidebar',
  SPLIT: 'Brand panel left (default)',
  SPLIT_REVERSED: 'Brand panel right',
  CENTERED: 'Form only',
};

type Draft = Required<Omit<ThemeTokens, 'colors'>> & {
  colors: Record<ThemeMode, Record<ThemeColor, string>>;
};

function draftOf(tokens: ThemeTokens): Draft {
  const theme = sanitizeTheme(tokens);
  return {
    ...themeDefaults,
    ...theme,
    colors: { light: resolvedColors(theme, 'light'), dark: resolvedColors(theme, 'dark') },
  };
}

export function contrastMessage(warning: ContrastWarning) {
  return `${warning.mode === 'dark' ? 'Dark' : 'Light'} theme: ${colorLabels[warning.foreground]} on ${colorLabels[
    warning.background
  ].toLowerCase()} is ${warning.ratio.toFixed(2)}:1, below the WCAG AA minimum of ${warning.minimum}:1.`;
}

/** V110 (MB-3a): the workspace's theme tokens as a plain form (the theme editor with drafts and history is MB-3c). */
export function ThemeForm({ blocked, onSaved }: { blocked?: string; onSaved: () => Promise<unknown> }) {
  const query = useQuery({
    queryKey: ['workspace-theme'],
    queryFn: () => request<ThemeResponse>('/admin/workspace-theme'),
  });
  if (query.isPending) return <p className="muted">Loading the workspace theme…</p>;
  if (query.isError) return <p className="form-error">{(query.error as Error).message}</p>;
  return (
    <ThemeFields
      saved={query.data}
      blocked={blocked}
      onSaved={async () => {
        await Promise.all([query.refetch(), onSaved()]);
      }}
    />
  );
}

function ThemeFields({
  saved,
  blocked,
  onSaved,
}: {
  saved: ThemeResponse;
  blocked?: string;
  onSaved: () => Promise<unknown>;
}) {
  const [draft, setDraft] = useState(() => draftOf(saved.tokens));
  const [pending, setPending] = useState(false);
  const [feedback, setFeedback] = useState<{ message: string; error?: boolean }>();
  const [warnings, setWarnings] = useState(saved.warnings);
  // Sent back on save: the server refuses it (409) when another administrator saved in between.
  const [revision, setRevision] = useState(saved.revision);
  const pendingRequest = useRef<{ payload: string; key: string } | undefined>(undefined);
  const set = <K extends keyof Draft>(key: K, value: Draft[K]) => setDraft((d) => ({ ...d, [key]: value }));
  const setColor = (mode: ThemeMode, token: ThemeColor, value: string) =>
    setDraft((d) => ({ ...d, colors: { ...d.colors, [mode]: { ...d.colors[mode], [token]: value } } }));

  async function save(tokens: ThemeTokens, message: string) {
    setPending(true);
    setFeedback(undefined);
    try {
      const body = { tokens, expectedRevision: revision };
      const payload = JSON.stringify(body);
      const key = pendingRequest.current?.payload === payload ? pendingRequest.current.key : newRequestKey();
      pendingRequest.current = { payload, key };
      const result = await request<ThemeResponse>('/admin/workspace-theme', body, key);
      pendingRequest.current = undefined;
      setWarnings(result.warnings);
      setRevision(result.revision);
      setFeedback({ message });
      await onSaved();
    } catch (error) {
      setFeedback({ message: (error as Error).message, error: true });
    } finally {
      setPending(false);
    }
  }

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    void save(draft, 'Workspace theme saved.');
  }

  return (
    <form className="branding-form theme-form" onSubmit={submit}>
      <fieldset disabled={pending || !!blocked}>
        <legend className="sr-only">Workspace theme</legend>
        {(['light', 'dark'] as const).map((mode) => (
          <fieldset key={mode} className="theme-colors">
            <legend>{mode === 'light' ? 'Light theme colors' : 'Dark theme colors'}</legend>
            {themeColors.map((token) => (
              <label key={token} className="theme-color">
                <input
                  type="color"
                  value={draft.colors[mode][token]}
                  onChange={(event) => setColor(mode, token, event.currentTarget.value)}
                />
                <span>{colorLabels[token]}</span>
                {draft.colors[mode][token] !== defaultColors[mode][token] && <em>changed</em>}
              </label>
            ))}
          </fieldset>
        ))}
        <div className="theme-options">
          <label className="field">
            <span>Body font</span>
            <select
              value={draft.fontBody}
              onChange={(e) => set('fontBody', e.target.value as Draft['fontBody'])}
            >
              {themeFonts.map((font) => (
                <option key={font} value={font}>
                  {fontLabels[font]}
                </option>
              ))}
            </select>
          </label>
          <label className="field">
            <span>Heading font</span>
            <select
              value={draft.fontHeading}
              onChange={(e) => set('fontHeading', e.target.value as Draft['fontHeading'])}
            >
              {themeFonts.map((font) => (
                <option key={font} value={font}>
                  {fontLabels[font]}
                </option>
              ))}
            </select>
          </label>
          <label className="field">
            <span>Text size (%)</span>
            <input
              type="number"
              required
              min={fontScaleRange.min}
              max={fontScaleRange.max}
              step={1}
              value={draft.fontScale}
              onChange={(e) => set('fontScale', e.target.valueAsNumber)}
            />
          </label>
          <label className="field">
            <span>Corner radius (px)</span>
            <input
              type="number"
              required
              min={radiusRange.min}
              max={radiusRange.max}
              step={1}
              value={draft.radius}
              onChange={(e) => set('radius', e.target.valueAsNumber)}
            />
          </label>
          <label className="field">
            <span>Density</span>
            <select
              value={draft.density}
              onChange={(e) => set('density', e.target.value as Draft['density'])}
            >
              {themeDensities.map((value) => (
                <option key={value} value={value}>
                  {optionLabels[value]}
                </option>
              ))}
            </select>
          </label>
          <label className="field">
            <span>Navigation</span>
            <select
              value={draft.navigation}
              onChange={(e) => set('navigation', e.target.value as Draft['navigation'])}
            >
              {themeNavigation.map((value) => (
                <option key={value} value={value}>
                  {optionLabels[value]}
                </option>
              ))}
            </select>
          </label>
          <label className="field">
            <span>Sign-in layout</span>
            <select
              value={draft.signInLayout}
              onChange={(e) => set('signInLayout', e.target.value as Draft['signInLayout'])}
            >
              {themeSignInLayouts.map((value) => (
                <option key={value} value={value}>
                  {optionLabels[value]}
                </option>
              ))}
            </select>
          </label>
        </div>
        <div className="theme-actions">
          <button type="submit" className="button primary small">
            {pending ? 'Saving…' : 'Save theme'}
          </button>
          <button
            type="button"
            className="button secondary small"
            onClick={() => {
              setDraft(draftOf({}));
              void save({}, 'Workspace theme reset to the defaults.');
            }}
          >
            Reset to defaults
          </button>
        </div>
      </fieldset>
      {blocked && <p className="readonly-note">{blocked}</p>}
      {feedback && (
        <p role={feedback.error ? 'alert' : 'status'} className={feedback.error ? 'form-error' : 'muted'}>
          {feedback.message}
        </p>
      )}
      {warnings.length > 0 && (
        <div className="theme-warnings" role="status">
          <strong>Contrast warnings</strong>
          <ul>
            {warnings.map((warning) => (
              <li key={`${warning.mode}-${warning.foreground}-${warning.background}`}>
                {contrastMessage(warning)}
              </li>
            ))}
          </ul>
        </div>
      )}
    </form>
  );
}
