import { useState } from 'react';
import { ArrowUpRight, Check, ClipboardList, Copy, Download, FileText, Sparkles } from 'lucide-react';
import { Link } from 'react-router-dom';
import { useWorkspace } from '../../app/workspace';
import { csv, fmt, text } from '../../lib/format';
import { download } from '../admin/api';
import { AssistantProse } from './AssistantProse';
import { brief } from './assistantBrief';

export type Answer = {
  summary: string;
  explanation: string | null;
  model: string | null;
  providerUnavailable: boolean;
  checkedAt: string | null;
  facts: { label: string; value: string }[];
  sources: { label: string; path: string; orderId: string | null }[];
  steps?: string[];
  action?: 'START_CYCLE_COUNT' | null;
  contextQuestion?: string;
  report?: ReportCard | null;
  /** DATA, HOWTO, NAVIGATION, SMALL_TALK, OUT_OF_SCOPE, UNSAFE, ROLE, REPORT or UNKNOWN. */
  scope?: string | null;
  /** A note about the answer itself, for example that a Sinhala question was answered in English. */
  notice?: string | null;
  /** Questions to try next, already limited to the workspace's plan and the user's role. */
  suggestions?: string[];
  period?: string | null;
  warehouse?: string | null;
  /** V134: the language the summary and facts are written in: en, si (Sinhala script) or si-Latn (Singlish). */
  language?: string | null;
};

export type ReportCard = {
  id: string;
  kind: string;
  title: string;
  period: string;
  findings: string[];
  tables: string[];
  fileName: string;
  expiresAt: string;
  files?: ReportFile[];
};

export type ReportFile = { label: string; url: string; fileName: string; rows: number };

export type CountInput = { warehouseId: string; warehouseName: string; blind: boolean };
type CountResult = { id: string; number: string; lines: number };

export type Turn = {
  id: string;
  question: string;
  page: string;
  contextQuestion?: string;
  answer?: Answer;
  error?: string;
  count?: { input: CountInput; saving?: boolean; error?: string; receipt?: CountResult };
};

export function AssistantReply({
  turn,
  canCount,
  saving,
  onCount,
  onClose,
  onAsk,
  busy = false,
  compact = false,
}: {
  turn: Turn;
  canCount: boolean;
  saving: boolean;
  onCount: (input: CountInput) => void;
  onClose: () => void;
  onAsk?: (question: string) => void;
  busy?: boolean;
  /** Phone width: a short answer with the rest under Details; the links to the pages stay in view. */
  compact?: boolean;
}) {
  const { openOrder } = useWorkspace();
  const [copyStatus, setCopyStatus] = useState<'ready' | 'copied' | 'failed'>('ready');
  const answer = turn.answer;
  if (!answer) return null;
  const steps = answer.steps ?? [];
  const report = answer.report ?? null;
  const suggestions = onAsk ? (answer.suggestions ?? []) : [];
  const replyText = answer.checkedAt ? answer.summary : (answer.explanation ?? answer.summary);
  // The suggestions are listed in the text for other clients; here they are buttons.
  const answerText = suggestions.length
    ? replyText
        .split('\n')
        .filter((line) => !suggestions.includes(line.replace(/^- /, '')))
        .join('\n')
        .trim()
    : replyText;
  const additionalExplanation =
    !report && answer.explanation && answer.explanation.trim() !== answerText.trim()
      ? answer.explanation
      : null;
  const canCopy = typeof navigator !== 'undefined' && !!navigator.clipboard?.writeText;
  const lang = answer.language ?? undefined;
  const short = compact && !report ? brief(answerText) : null;
  const folded =
    !!short && (!!short.rest || steps.length > 0 || answer.facts.length > 0 || !!additionalExplanation);

  async function copyAnswer() {
    if (!answer) return;
    const sections = [
      answerText,
      steps.map((step, index) => `${index + 1}. ${step}`).join('\n'),
      report?.findings.length ? 'Findings\n' + report.findings.join('\n') : '',
      report && answer.explanation ? 'AI analysis\n' + answer.explanation : '',
      answer.facts.map(({ label, value }) => `${label} — ${value}`).join('\n'),
      answer.sources.length ? 'Open\n' + answer.sources.map(({ label }) => label).join('\n') : '',
    ];
    try {
      await navigator.clipboard.writeText(sections.filter(Boolean).join('\n\n'));
      setCopyStatus('copied');
    } catch {
      setCopyStatus('failed');
    }
  }

  return (
    <section className="assistant-answer" aria-label="Ask ERP answer">
      <h3 className="assistant-answer-author">
        <span className="assistant-avatar">
          <Sparkles size={16} aria-hidden />
        </span>
        <span>Ask ERP</span>
      </h3>
      <div className="assistant-answer-body">
        <div lang={lang}>
          <AssistantProse text={short ? short.head : answerText} />
        </div>
        {answer.notice && <p className="assistant-mode assistant-language">{answer.notice}</p>}
        {suggestions.length > 0 && (
          <div className="assistant-suggestions" aria-label="Suggested questions">
            {suggestions.map((question) => (
              <button
                key={question}
                type="button"
                className="assistant-suggestion"
                disabled={busy}
                onClick={() => onAsk?.(question)}
              >
                {question}
              </button>
            ))}
          </div>
        )}
        {folded ? (
          <details className="assistant-explanation assistant-details">
            <summary>{lang === 'si' ? 'විස්තර' : 'Details'}</summary>
            {short?.rest && (
              <div lang={lang}>
                <AssistantProse text={short.rest} />
              </div>
            )}
            {steps.length > 0 && <Steps steps={steps} />}
            {answer.facts.length > 0 && <Facts answer={answer} report={report} lang={lang} />}
            {additionalExplanation && (
              <div className="assistant-answer-section">
                <h4>AI explanation</h4>
                <AssistantProse text={additionalExplanation} />
              </div>
            )}
          </details>
        ) : (
          steps.length > 0 && <Steps steps={steps} />
        )}
        {report && <ReportPanel report={report} />}
        {!folded && answer.facts.length > 0 && <Facts answer={answer} report={report} lang={lang} />}
        {report && report.findings.length > 0 && (
          <div className="assistant-answer-section">
            <h4>Findings</h4>
            <ul className="assistant-findings">
              {report.findings.map((finding) => (
                <li key={finding}>{finding}</li>
              ))}
            </ul>
          </div>
        )}
        {report && answer.explanation && (
          <div className="assistant-answer-section">
            <h4>AI analysis</h4>
            <AssistantProse text={answer.explanation} />
            <p className="assistant-mode">
              Written from the figures in this report only. Check it before acting on it.
            </p>
          </div>
        )}
        {!folded && additionalExplanation && (
          <details className="assistant-explanation">
            <summary>AI explanation</summary>
            <AssistantProse text={additionalExplanation} />
          </details>
        )}
        {answer.action === 'START_CYCLE_COUNT' && (canCount || turn.count?.receipt) && (
          <CountReview turn={turn} saving={saving} onCount={onCount} onClose={onClose} />
        )}
        {answer.sources.length > 0 && (
          <div className="assistant-answer-section">
            <h4>Open</h4>
            <div className="assistant-sources">
              {answer.sources.map((source) => (
                <Link
                  key={source.orderId ?? source.path}
                  to={source.path}
                  className="assistant-source"
                  onClick={() => {
                    onClose();
                    if (source.orderId) openOrder(source.orderId);
                  }}
                >
                  {source.label}
                  <ArrowUpRight size={14} aria-hidden />
                </Link>
              ))}
            </div>
          </div>
        )}
        {(answer.checkedAt || answer.model || answer.providerUnavailable || canCopy) && (
          <div className="assistant-answer-footer">
            {answer.providerUnavailable && (
              <p className="assistant-mode">Using ERP guidance while AI is busy.</p>
            )}
            {answer.checkedAt && (
              <p className="assistant-mode">
                Checked{' '}
                <time dateTime={answer.checkedAt}>
                  {new Date(answer.checkedAt).toLocaleString(undefined, {
                    dateStyle: 'medium',
                    timeStyle: 'short',
                    timeZone: 'Asia/Colombo',
                  })}
                </time>{' '}
                (Colombo time)
              </p>
            )}
            {answer.model && <p className="assistant-mode">AI model {answer.model}</p>}
            {canCopy && (
              <button
                className="button secondary small assistant-copy"
                type="button"
                onClick={() => void copyAnswer()}
              >
                {copyStatus === 'copied' ? <Check size={14} aria-hidden /> : <Copy size={14} aria-hidden />}
                {copyStatus === 'copied' ? 'Copied' : 'Copy answer'}
              </button>
            )}
            {copyStatus !== 'ready' && (
              <span role="status" className={copyStatus === 'copied' ? 'sr-only' : 'assistant-mode'}>
                {copyStatus === 'copied'
                  ? 'Answer copied.'
                  : 'Copy unavailable. You can select the answer text to copy it.'}
              </span>
            )}
          </div>
        )}
      </div>
    </section>
  );
}

function Steps({ steps }: { steps: string[] }) {
  return (
    <div className="assistant-answer-section">
      <h4>Steps</h4>
      <ol className="assistant-steps">
        {steps.map((step) => (
          <li key={step}>{step}</li>
        ))}
      </ol>
    </div>
  );
}

function Facts({ answer, report, lang }: { answer: Answer; report: ReportCard | null; lang?: string }) {
  return (
    <div className="assistant-evidence">
      <div className="assistant-evidence-heading">
        <h4>{report ? 'Key figures' : 'ERP facts'}</h4>
        <button
          className="button secondary small"
          type="button"
          onClick={() =>
            csv(
              report ? report.fileName.replace(/\.pdf$/, '') : 'erp-answer',
              answer.facts.map(({ label, value }) => ({ id: label, field: label, value })),
            )
          }
        >
          <Download size={14} aria-hidden /> Export facts
        </button>
      </div>
      <dl className="assistant-facts" lang={lang}>
        {answer.facts.map((fact) => (
          <div key={fact.label}>
            <dt>{fact.label}</dt>
            <dd>{fact.value}</dd>
          </div>
        ))}
      </dl>
    </div>
  );
}

function ReportPanel({ report }: { report: ReportCard }) {
  const [state, setState] = useState<{ busy: boolean; error?: string; done?: boolean }>({ busy: false });
  const [file, setFile] = useState<{ busy?: string; error?: string; done?: string }>({});

  async function saveFile(f: ReportFile) {
    setFile({ busy: f.fileName });
    try {
      await download(f.url.replace(/^\/api/, ''), f.fileName);
      setFile({ done: f.label });
    } catch (error) {
      setFile({ error: error instanceof Error ? error.message : 'The download failed. Try again.' });
    }
  }

  async function save() {
    setState({ busy: true });
    try {
      await download(`/assistant/reports/${encodeURIComponent(report.id)}/pdf`, report.fileName);
      setState({ busy: false, done: true });
    } catch (error) {
      setState({
        busy: false,
        error: error instanceof Error ? error.message : 'The download failed. Try again.',
      });
    }
  }

  return (
    <div className="assistant-action assistant-report">
      <strong>
        <FileText size={17} aria-hidden /> {report.title}
      </strong>
      <p>{report.period}</p>
      {report.tables.length > 0 && <p className="assistant-mode">Includes {report.tables.join(', ')}.</p>}
      <button
        className="button primary small"
        type="button"
        disabled={state.busy}
        onClick={() => void save()}
      >
        <Download size={14} aria-hidden /> {state.busy ? 'Preparing PDF…' : 'Download PDF'}
      </button>
      {!!report.files?.length && (
        <div className="assistant-report-files" role="group" aria-label="IRD upload files">
          {report.files.map((f) => (
            <button
              key={f.fileName}
              className="button secondary small"
              type="button"
              disabled={file.busy === f.fileName}
              title={f.fileName}
              onClick={() => void saveFile(f)}
            >
              <Download size={14} aria-hidden /> {f.label.replace(/^VAT /, '')} ({f.rows})
            </button>
          ))}
        </div>
      )}
      {file.error && <p role="alert">{file.error}</p>}
      {file.done && (
        <p role="status" className="assistant-mode">
          {file.done} downloaded as a CSV in the IRD upload format.
        </p>
      )}
      {state.error && <p role="alert">{state.error}</p>}
      {state.done && (
        <p role="status" className="assistant-mode">
          PDF downloaded. The download link stays available for an hour.
        </p>
      )}
    </div>
  );
}

function CountReview({
  turn,
  saving,
  onCount,
  onClose,
}: {
  turn: Turn;
  saving: boolean;
  onCount: (input: CountInput) => void;
  onClose: () => void;
}) {
  const { data, user } = useWorkspace();
  const count = turn.count;
  const [warehouseId, setWarehouseId] = useState(count?.input.warehouseId ?? '');
  const [blind, setBlind] = useState(count?.input.blind ?? false);
  const warehouses = (data?.warehouses ?? []).filter((warehouse) => warehouse.active !== false);
  const warehouse = warehouses.find((item) => item.id === warehouseId);
  const reviewed = count?.input ?? (warehouse && { warehouseId, warehouseName: text(warehouse.name), blind });
  const readOnly = !!(user.entitlements?.readOnly || data?.licence?.readOnly);

  if (count?.receipt) {
    const { id, number, lines } = count.receipt;
    return (
      <div className="assistant-action">
        <strong>
          <Check size={17} aria-hidden /> Cycle count {number} started
        </strong>
        <p>
          {count.input.warehouseName} · {fmt(lines)} {lines === 1 ? 'lot' : 'lots'} ready to count
        </p>
        <Link
          className="button secondary small"
          to={`/inventory?tab=counts&count=${encodeURIComponent(id)}`}
          onClick={onClose}
        >
          Open count sheet
          <ArrowUpRight size={14} aria-hidden />
        </Link>
      </div>
    );
  }
  return (
    <form
      className="assistant-action"
      onSubmit={(event) => {
        event.preventDefault();
        if (reviewed && !readOnly && !saving) onCount(reviewed);
      }}
    >
      <strong>
        <ClipboardList size={17} aria-hidden /> Review cycle count
      </strong>
      <p>Starting the count records the current quantities for eligible lots in the selected warehouse.</p>
      {count ? (
        <p>
          {count.input.warehouseName} · {count.input.blind ? 'Blind count' : 'Standard count'}
        </p>
      ) : (
        <>
          <label className="assistant-field">
            Warehouse
            <select value={warehouseId} onChange={(event) => setWarehouseId(event.target.value)} required>
              <option value="">Choose a warehouse</option>
              {warehouses.map((item) => (
                <option key={item.id} value={item.id}>
                  {text(item.name)}
                </option>
              ))}
            </select>
          </label>
          <label className="assistant-checkbox">
            <input type="checkbox" checked={blind} onChange={(event) => setBlind(event.target.checked)} />
            Hide expected quantities from counters
          </label>
        </>
      )}
      {readOnly && <p role="status">This workspace is read-only.</p>}
      {data && !warehouses.length && !count && <p role="status">There are no active warehouses to count.</p>}
      {count?.error && <p role="alert">{count.error}</p>}
      <button
        className="button primary small"
        type="submit"
        disabled={!reviewed || saving || count?.saving || readOnly}
      >
        {count?.saving ? 'Starting count…' : count?.error ? 'Retry start' : 'Confirm and start count'}
      </button>
    </form>
  );
}
