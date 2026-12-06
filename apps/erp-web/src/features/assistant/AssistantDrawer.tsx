import { useEffect, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { ArrowUpRight, LoaderCircle, Send } from 'lucide-react';
import { Link } from 'react-router-dom';
import { useQuery } from '@tanstack/react-query';
import { Overlay } from '../../components';
import { useWorkspace } from '../../app/workspace';
import { request } from '../../lib/api';
import './assistant.css';

type Settings = { enabled: boolean; openRouter: boolean; liveExplanations: boolean };
type Answer = {
  summary: string;
  explanation: string | null;
  model: string | null;
  providerUnavailable: boolean;
  checkedAt: string | null;
  facts: { label: string; value: string }[];
  sources: { label: string; path: string; orderId: string | null }[];
};

export function AssistantDrawer({ page, onClose }: { page: string; onClose: () => void }) {
  const { user, openOrder } = useWorkspace();
  const settings = useQuery({
    queryKey: ['assistant-settings', user.tenant.id, user.id],
    queryFn: ({ signal }) => request<Settings>('/assistant/settings', undefined, undefined, { signal }),
    staleTime: 30_000,
  });
  const [question, setQuestion] = useState('');
  const [answer, setAnswer] = useState<Answer>();
  const [error, setError] = useState('');
  const [asking, setAsking] = useState(false);
  const active = useRef<AbortController | null>(null);

  useEffect(() => () => active.current?.abort(), []);

  async function ask(value: string) {
    const trimmed = value.trim();
    if (!trimmed || active.current || !settings.data?.enabled) return;
    const controller = new AbortController();
    active.current = controller;
    setQuestion(value);
    setAsking(true);
    setError('');
    setAnswer(undefined);
    try {
      const result = await request<Answer>('/assistant/ask', { question: trimmed, page }, undefined, {
        signal: controller.signal,
      });
      if (!controller.signal.aborted) setAnswer(result);
    } catch (e) {
      if (!controller.signal.aborted) setError((e as Error).message);
    } finally {
      if (!controller.signal.aborted) setAsking(false);
      active.current = null;
    }
  }

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    void ask(question);
  }

  return (
    <Overlay
      title="Ask ERP"
      subtitle="Find records and understand your work in plain English"
      drawer
      onClose={onClose}
    >
      <div className="drawer-body assistant-body">
        {settings.isPending && <p role="status">Loading Ask ERP…</p>}
        {settings.isError && (
          <div className="assistant-error">
            <p role="alert">Ask ERP is unavailable. You can still use workspace search and Help.</p>
            <button className="button secondary small" onClick={() => void settings.refetch()}>
              Try again
            </button>
          </div>
        )}
        {settings.data && !settings.data.enabled && <p>Ask ERP is turned off for this installation.</p>}
        {settings.data?.enabled && (
          <>
            <form className="assistant-form" onSubmit={submit}>
              <label htmlFor="assistant-question">Your question</label>
              <textarea
                id="assistant-question"
                value={question}
                onChange={(event) => setQuestion(event.target.value)}
                placeholder="For example, how do I check a lot’s status?"
                maxLength={500}
                rows={3}
                required
              />
              <p className="muted assistant-mode">
                {settings.data.openRouter
                  ? settings.data.liveExplanations
                    ? 'OpenRouter can receive your question and selected ERP facts for an explanation.'
                    : 'OpenRouter can explain built-in guide text. Your typed question and record lookups stay in the ERP.'
                  : 'Local mode uses built-in help and current ERP records.'}
              </p>
              <div className="assistant-submit">
                <button className="button primary" type="submit" disabled={asking || !question.trim()}>
                  {asking ? (
                    <LoaderCircle size={16} className="spin" aria-hidden />
                  ) : (
                    <Send size={16} aria-hidden />
                  )}
                  Ask ERP
                </button>
              </div>
            </form>
            {!answer && !asking && !error && (
              <div className="assistant-suggestions">
                <button
                  className="button secondary small"
                  onClick={() => void ask('Where do I check stock?')}
                >
                  Check stock
                </button>
                <button
                  className="button secondary small"
                  onClick={() => void ask('How do I issue materials?')}
                >
                  Issue materials
                </button>
              </div>
            )}
            {asking && <p role="status">Checking ERP sources…</p>}
            {error && (
              <p role="alert" className="assistant-error">
                {error}
              </p>
            )}
            {answer && (
              <section className="assistant-answer" aria-label="Answer" aria-live="polite">
                <p className="assistant-summary">{answer.summary}</p>
                {answer.explanation && (
                  <div className="assistant-explanation">
                    <h3>AI explanation</h3>
                    <p>{answer.explanation}</p>
                    {answer.model && <p className="muted assistant-mode">Model {answer.model}</p>}
                  </div>
                )}
                {answer.providerUnavailable && (
                  <p className="muted assistant-mode">
                    Free AI models are unavailable right now. The local ERP answer is still available.
                  </p>
                )}
                {answer.facts.length > 0 && (
                  <dl className="assistant-facts">
                    {answer.facts.map((fact) => (
                      <div key={fact.label}>
                        <dt>{fact.label}</dt>
                        <dd>{fact.value}</dd>
                      </div>
                    ))}
                  </dl>
                )}
                {answer.checkedAt && (
                  <p className="muted assistant-mode">
                    Checked{' '}
                    {new Date(answer.checkedAt).toLocaleString(undefined, {
                      dateStyle: 'medium',
                      timeStyle: 'short',
                      timeZone: 'Asia/Colombo',
                    })}{' '}
                    (Colombo time)
                  </p>
                )}
                <div className="assistant-sources">
                  {answer.sources.map((source) => (
                    <Link
                      className="button secondary small"
                      key={source.orderId ?? source.path}
                      to={source.path}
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
              </section>
            )}
          </>
        )}
      </div>
    </Overlay>
  );
}
