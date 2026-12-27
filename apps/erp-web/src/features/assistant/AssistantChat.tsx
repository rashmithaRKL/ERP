import { useEffect, useLayoutEffect, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { useQuery } from '@tanstack/react-query';
import { AnimatePresence } from 'motion/react';
import {
  ArrowRight,
  ArrowUp,
  Boxes,
  ChartNoAxesCombined,
  ClipboardList,
  Factory,
  FileText,
  MessageSquare,
  Plus,
  Sparkles,
  Square,
} from 'lucide-react';
import { Overlay } from '../../components';
import { usePlatform } from '../../app/platform';
import { useWorkspace } from '../../app/workspace';
import { request } from '../../lib/api';
import { newRequestKey } from '../../lib/idempotency';
import { useInventoryCommand } from '../inventory/api';
import { AssistantReply } from './AssistantReply';
import type { Answer, CountInput, Turn } from './AssistantReply';
import './assistant.css';

type Settings = {
  enabled: boolean;
  openRouter: boolean;
  liveExplanations: boolean;
  /** Example questions limited to the workspace's plan and the user's role. */
  suggestions?: string[];
  /** V134: tap-to-ask owner questions per language (en, si, si-Latn), limited the same way. */
  examples?: Examples[];
};
type Examples = { language: string; label: string; questions: string[] };
type Chat = { id: string; turns: Turn[] };
const prompts = [
  { label: 'Find stock', question: 'Where do I check stock?', icon: Boxes },
  { label: 'Issue materials', question: 'How do I issue materials?', icon: Factory },
  { label: 'Review operations', question: 'Compare operations this week', icon: ChartNoAxesCombined },
  { label: 'Start a cycle count', question: 'Start a cycle count', icon: ClipboardList },
  {
    label: 'Create a report',
    question: 'Generate a business overview report for this month',
    icon: FileText,
  },
];

export function AssistantChat({ open, page, onClose }: { open: boolean; page: string; onClose: () => void }) {
  const { user, can, data } = useWorkspace();
  const { sheet } = usePlatform();
  const settings = useQuery({
    queryKey: ['assistant-settings', user.tenant.id, user.id],
    queryFn: ({ signal }) => request<Settings>('/assistant/settings', undefined, undefined, { signal }),
    enabled: open,
    staleTime: 30_000,
  });
  const inventory = useInventoryCommand();
  const [chats, setChats] = useState<Chat[]>([]);
  const [chatId, setChatId] = useState<string>();
  const [draft, setDraft] = useState('');
  const [pending, setPending] = useState<{ chatId: string; turnId: string }>();
  const [exampleLanguage, setExampleLanguage] = useState(() =>
    typeof navigator !== 'undefined' && navigator.language?.toLowerCase().startsWith('si') ? 'si' : 'en',
  );
  const active = useRef<AbortController | null>(null);
  const saving = useRef(false);
  const layout = useRef<HTMLDivElement>(null);
  const transcript = useRef<HTMLDivElement>(null);
  const latestArticle = useRef<HTMLElement>(null);
  const composer = useRef<HTMLTextAreaElement>(null);
  const chat = chats.find((item) => item.id === chatId);
  const turns = chat?.turns;
  const latest = turns?.at(-1);
  const canCount = can('PLANNER', 'WAREHOUSE');
  const enabled = settings.data?.enabled === true;
  const examples = settings.data?.examples ?? [];
  const shownExamples = examples.find((set) => set.language === exampleLanguage) ?? examples[0];

  useEffect(() => () => active.current?.abort(), []);
  useLayoutEffect(() => {
    const viewport = window.visualViewport;
    const dialog = layout.current?.closest('dialog');
    if (!open || !viewport || !dialog) return;
    const syncViewport = () => {
      dialog.style.setProperty('--assistant-viewport-left', `${viewport.offsetLeft}px`);
      dialog.style.setProperty('--assistant-viewport-top', `${viewport.offsetTop}px`);
      dialog.style.setProperty('--assistant-viewport-width', `${viewport.width}px`);
      dialog.style.setProperty('--assistant-viewport-height', `${viewport.height}px`);
    };
    syncViewport();
    viewport.addEventListener('resize', syncViewport);
    viewport.addEventListener('scroll', syncViewport);
    return () => {
      viewport.removeEventListener('resize', syncViewport);
      viewport.removeEventListener('scroll', syncViewport);
    };
  }, [open]);
  useLayoutEffect(() => {
    const area = transcript.current;
    const article = latestArticle.current;
    if (!open || !area || !article) return;
    area.scrollTop += article.getBoundingClientRect().top - area.getBoundingClientRect().top - 20;
  }, [open, latest?.id, latest?.answer, latest?.error]);

  function updateTurn(id: string, turnId: string, patch: Partial<Turn>) {
    setChats((items) =>
      items.map((item) =>
        item.id === id
          ? { ...item, turns: item.turns.map((turn) => (turn.id === turnId ? { ...turn, ...patch } : turn)) }
          : item,
      ),
    );
  }

  async function ask(value: string, retry?: Turn) {
    const question = value.trim();
    if (!question || active.current || !enabled) return;
    const id = chat?.id ?? newRequestKey();
    const turnId = retry?.id ?? newRequestKey();
    const turnPage = retry?.page ?? page;
    const contextQuestion = retry
      ? retry.contextQuestion
      : turns
          ?.slice()
          .reverse()
          .find((turn) => turn.answer)?.answer?.contextQuestion;
    // The last answered exchanges, so the server can resolve "and last month?" and keep the thread.
    const history = (turns ?? [])
      .filter((turn) => turn.answer && turn.id !== retry?.id)
      .slice(-3)
      .map((turn) => ({ question: turn.question, answer: (turn.answer?.summary ?? '').slice(0, 1500) }));
    const controller = new AbortController();
    active.current = controller;
    setChatId(id);
    setPending({ chatId: id, turnId });
    if (retry) {
      updateTurn(id, turnId, { error: undefined });
    } else {
      setDraft('');
      const turn = { id: turnId, question, page: turnPage, contextQuestion };
      setChats((items) =>
        chat
          ? items.map((item) =>
              item.id === id
                ? { ...item, turns: [item.turns[0], ...item.turns.slice(1).slice(-38), turn] }
                : item,
            )
          : [{ id, turns: [turn] }, ...items].slice(0, 12),
      );
    }
    const timeout = window.setTimeout(
      () => controller.abort(new Error('The answer timed out. Try again.')),
      35_000,
    );
    try {
      const answer = await request<Answer>(
        '/assistant/ask',
        { question, page: turnPage, contextQuestion, history },
        undefined,
        {
          signal: controller.signal,
        },
      );
      updateTurn(id, turnId, { answer });
    } catch (error) {
      const reason = controller.signal.aborted ? controller.signal.reason : error;
      updateTurn(id, turnId, {
        error: reason instanceof Error ? reason.message : 'Ask ERP could not answer. Try again.',
      });
    } finally {
      window.clearTimeout(timeout);
      active.current = null;
      setPending(undefined);
    }
  }

  async function startCount(turn: Turn, input: CountInput) {
    if (
      !chat ||
      !canCount ||
      !enabled ||
      saving.current ||
      turn.count?.receipt ||
      user.entitlements?.readOnly ||
      data?.licence?.readOnly
    )
      return;
    saving.current = true;
    const id = chat.id;
    // Retain the same warehouse, options and idempotency key if a response is lost.
    const reviewed = turn.count?.input ?? input;
    updateTurn(id, turn.id, { count: { input: reviewed, saving: true } });
    try {
      const receipt = await inventory.run<{ id: string; number: string; lines: number }>(
        '/inventory/counts',
        {
          warehouseId: reviewed.warehouseId,
          blind: reviewed.blind,
        },
        turn.id,
      );
      updateTurn(id, turn.id, { count: { input: reviewed, receipt } });
    } catch (error) {
      updateTurn(id, turn.id, { count: { input: reviewed, error: (error as Error).message } });
    } finally {
      saving.current = false;
    }
  }

  function selectChat(id?: string) {
    setChatId(id);
    setDraft('');
    composer.current?.focus();
  }

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    void ask(draft);
  }

  return (
    <AnimatePresence>
      {open && (
        <Overlay title="Ask ERP" className="assistant-dialog" onClose={onClose}>
          <div className="assistant-layout" ref={layout}>
            <aside className="assistant-sidebar" aria-label="Chat history">
              <button className="assistant-new" type="button" onClick={() => selectChat()}>
                <Plus size={17} aria-hidden /> New chat
              </button>
              {chats.length > 0 && (
                <div className="assistant-history">
                  <h3>Recent chats</h3>
                  {chats.map((item) => (
                    <button
                      key={item.id}
                      type="button"
                      aria-current={item.id === chatId ? 'true' : undefined}
                      title={item.turns[0].question}
                      onClick={() => selectChat(item.id)}
                    >
                      <MessageSquare size={15} aria-hidden />
                      <span>{item.turns[0].question}</span>
                    </button>
                  ))}
                </div>
              )}
            </aside>
            <div className="assistant-main">
              <div
                className="assistant-transcript"
                ref={transcript}
                role="log"
                aria-label="Conversation"
                tabIndex={0}
              >
                <div className="assistant-thread">
                  {settings.isPending && <p role="status">Opening Ask ERP…</p>}
                  {settings.isError && (
                    <div className="assistant-notice">
                      <p role="alert">Ask ERP is unavailable right now.</p>
                      <button className="button secondary small" onClick={() => void settings.refetch()}>
                        Try again
                      </button>
                    </div>
                  )}
                  {settings.data && !enabled && <p>Ask ERP is turned off for this installation.</p>}
                  {enabled && !turns?.length && (
                    <div className="assistant-welcome">
                      <span className="assistant-mark">
                        <Sparkles size={26} aria-hidden />
                      </span>
                      <h3>How can I help with your ERP?</h3>
                      <p>
                        Ask about your own records, build reports with a PDF, or ask how to do something in
                        the system. I only answer about this workspace and the system.
                      </p>
                      {shownExamples && (
                        <div className="assistant-examples">
                          <div
                            className="assistant-example-languages"
                            role="group"
                            aria-label="Example language"
                          >
                            {examples.map((set) => (
                              <button
                                key={set.language}
                                type="button"
                                lang={set.language}
                                aria-pressed={set.language === shownExamples.language}
                                onClick={() => setExampleLanguage(set.language)}
                              >
                                {set.label}
                              </button>
                            ))}
                          </div>
                          <div
                            className="assistant-suggestions"
                            aria-label="Example questions"
                            lang={shownExamples.language}
                          >
                            {shownExamples.questions.map((question) => (
                              <button
                                key={question}
                                type="button"
                                className="assistant-suggestion"
                                disabled={!!pending}
                                onClick={() => void ask(question)}
                              >
                                {question}
                              </button>
                            ))}
                          </div>
                        </div>
                      )}
                      <div className="assistant-prompts">
                        {(settings.data?.suggestions?.length
                          ? settings.data.suggestions.map((question) => ({
                              label: question,
                              question,
                              icon: Sparkles,
                            }))
                          : prompts.filter((prompt) => prompt.icon !== ClipboardList || canCount)
                        ).map(({ label, question, icon: Icon }) => (
                          <button
                            key={label}
                            type="button"
                            disabled={!!pending}
                            onClick={() => void ask(question)}
                          >
                            <Icon size={18} aria-hidden />
                            <span>{label}</span>
                            <ArrowRight size={15} aria-hidden />
                          </button>
                        ))}
                      </div>
                    </div>
                  )}
                  {enabled &&
                    turns?.map((turn) => (
                      <article
                        className="assistant-turn"
                        key={turn.id}
                        ref={turn.id === latest?.id ? latestArticle : undefined}
                      >
                        <p className="assistant-question">
                          <span className="sr-only">You: </span>
                          {turn.question}
                        </p>
                        {pending?.turnId === turn.id && (
                          <p className="assistant-progress" role="status">
                            <Sparkles size={17} aria-hidden /> Checking ERP sources…
                          </p>
                        )}
                        {turn.error && (
                          <div className="assistant-notice">
                            <p role="alert">{turn.error}</p>
                            <button
                              className="button secondary small"
                              disabled={!!pending}
                              onClick={() => void ask(turn.question, turn)}
                            >
                              Retry question
                            </button>
                          </div>
                        )}
                        {turn.answer && (
                          <AssistantReply
                            turn={turn}
                            canCount={canCount}
                            saving={inventory.busy}
                            onCount={(input) => void startCount(turn, input)}
                            onClose={onClose}
                            onAsk={(question) => void ask(question)}
                            busy={!!pending}
                            compact={sheet}
                          />
                        )}
                      </article>
                    ))}
                </div>
              </div>
              {enabled && (
                <form className="assistant-compose" onSubmit={submit}>
                  <div className="assistant-input">
                    <textarea
                      ref={composer}
                      aria-label="Message Ask ERP"
                      placeholder="Ask about your workspace…"
                      rows={2}
                      maxLength={500}
                      value={draft}
                      onChange={(event) => setDraft(event.target.value)}
                      onKeyDown={(event) => {
                        if (event.key === 'Enter' && !event.shiftKey && !event.nativeEvent.isComposing) {
                          event.preventDefault();
                          void ask(draft);
                        }
                      }}
                    />
                    {pending ? (
                      <button
                        className="assistant-send"
                        type="button"
                        aria-label="Stop response"
                        title="Stop response"
                        onClick={() => active.current?.abort(new Error('Response stopped.'))}
                      >
                        <Square size={16} aria-hidden />
                      </button>
                    ) : (
                      <button
                        className="assistant-send"
                        type="submit"
                        disabled={!draft.trim()}
                        aria-label="Send message"
                        title="Send message"
                      >
                        <ArrowUp size={20} aria-hidden />
                      </button>
                    )}
                  </div>
                  <p className="assistant-mode">
                    {settings.data?.liveExplanations
                      ? 'OpenRouter can receive your question and selected ERP facts.'
                      : settings.data?.openRouter
                        ? 'OpenRouter explains built-in guides. Questions and record lookups stay in your ERP.'
                        : 'Answers use built-in guides and current ERP records.'}
                  </p>
                </form>
              )}
            </div>
          </div>
        </Overlay>
      )}
    </AnimatePresence>
  );
}
