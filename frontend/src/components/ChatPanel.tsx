import { useEffect, useRef, useState, type FormEvent, type KeyboardEvent } from "react";
import type { DocScope } from "../App";
import { api, type AnswerMode, type AskResult, type ChatOptions, type ConversationEvent, type SearchHit } from "../api";
import DocumentPreview from "./DocumentPreview";
import Icon, { Logo, type IconName } from "./Icons";
import Markdown from "./Markdown";

type Mode = "ask" | "search";

type Message =
  | { id: number; role: "user"; text: string; mode: Mode }
  | { id: number; role: "answer"; result: AskResult; streaming?: boolean; stopped?: boolean; messageId?: string; feedback?: number | null }
  | { id: number; role: "results"; hits: SearchHit[]; query: string }
  | { id: number; role: "error"; text: string };

interface Props {
  canEdit: boolean;
  /** Shown in the greeting. */
  userName?: string;
  /** Conversation to show; null = a new, empty chat. */
  conversationId: string | null;
  /** Only answer from this document (a new chat started with "Ask about this document"). */
  scope?: DocScope | null;
  onClearScope?: () => void;
  /** Called when the server creates/continues a conversation for a message we sent. */
  onConversation: (c: ConversationEvent) => void;
  onError: (err: unknown) => string;
}

interface Example {
  icon: IconName;
  title: string;
  sub: string;
  prompt: string;
}

const DOC_EXAMPLES: Example[] = [
  { icon: "book", title: "Summarize my documents", sub: "The main ideas, with citations", prompt: "Summarize the main ideas in my documents" },
  { icon: "bulb", title: "Key points", sub: "What should I know first?", prompt: "What are the key points I should know?" },
];
const GENERAL_EXAMPLES: Example[] = [
  { icon: "shield", title: "Explain HTTPS", sub: "In simple terms", prompt: "Explain how HTTPS works in simple terms" },
  { icon: "table", title: "Compare databases", sub: "SQL vs NoSQL in a table", prompt: "Compare SQL and NoSQL databases in a table" },
  { icon: "code", title: "Write some code", sub: "A Python function that reverses a string", prompt: "Write a Python function that reverses a string" },
];
const EXAMPLES: Record<AnswerMode, Example[]> = {
  auto: [DOC_EXAMPLES[0], ...GENERAL_EXAMPLES],
  documents: [...DOC_EXAMPLES, { icon: "sparkle", title: "Explain a topic", sub: "Simply, from your documents", prompt: "Explain this topic simply" }],
  general: [...GENERAL_EXAMPLES, { icon: "zap", title: "Brainstorm", sub: "Five ideas for a weekend project", prompt: "Give me five ideas for a weekend coding project" }],
};

const SCOPED_EXAMPLES: Example[] = [
  { icon: "book", title: "Summarize it", sub: "The main ideas, with citations", prompt: "Summarize this document" },
  { icon: "bulb", title: "Key points", sub: "What should I take away?", prompt: "What are the key points of this document?" },
  { icon: "target", title: "Action items", sub: "Decisions, dates and next steps", prompt: "List any decisions, dates and action items in this document" },
  { icon: "sparkle", title: "Explain simply", sub: "As if I were new to the topic", prompt: "Explain this document simply, as if I were new to the topic" },
];

const MODE_ICON: Record<AnswerMode, IconName> = { auto: "sparkle", documents: "doc", general: "globe" };

function greeting(): string {
  const h = new Date().getHours();
  return h < 5 ? "Good evening" : h < 12 ? "Good morning" : h < 18 ? "Good afternoon" : "Good evening";
}

const ANSWER_MODES: { value: AnswerMode; label: string; hint: string }[] = [
  { value: "auto", label: "Auto", hint: "Uses your documents when they answer the question, otherwise general knowledge" },
  { value: "documents", label: "My documents", hint: "Answers come only from your documents" },
  { value: "general", label: "General knowledge", hint: "A general AI assistant; your documents are not used" },
];

const MODE_KEY = "vectorflow.answerMode";
const MODEL_KEY = "vectorflow.model";

function load(key: string): string | null {
  try {
    return localStorage.getItem(key);
  } catch {
    return null;
  }
}

function save(key: string, value: string) {
  try {
    localStorage.setItem(key, value);
  } catch {
    /* storage unavailable */
  }
}

let nextId = 1;

export default function ChatPanel({ canEdit, userName, conversationId, scope = null, onClearScope, onConversation, onError }: Props) {
  const [mode, setMode] = useState<Mode>("ask");
  const [input, setInput] = useState("");
  const [category, setCategory] = useState("");
  const [answerMode, setAnswerMode] = useState<AnswerMode>(() => {
    const saved = load(MODE_KEY);
    return saved === "documents" || saved === "general" ? saved : "auto";
  });
  const [model, setModel] = useState<string>(() => load(MODEL_KEY) ?? "");
  const [options, setOptions] = useState<ChatOptions | null>(null);
  const [preview, setPreview] = useState<OpenDoc | null>(null);
  const [messages, setMessages] = useState<Message[]>([]);
  const [busy, setBusy] = useState(false);
  const [loading, setLoading] = useState(false);
  const bottomRef = useRef<HTMLDivElement>(null);
  const textareaRef = useRef<HTMLTextAreaElement>(null);
  const abortRef = useRef<AbortController | null>(null);
  // The conversation this panel is already showing (so selecting it again doesn't reload mid-stream).
  const shownConversation = useRef<string | null>(null);

  // Which models the server allows (the picker is hidden until this arrives).
  useEffect(() => {
    let cancelled = false;
    api
      .chatOptions()
      .then((o) => {
        if (cancelled) return;
        setOptions(o);
        setModel((m) => (o.models.includes(m) ? m : o.default_model));
      })
      .catch(() => {
        /* the server default model is used */
      });
    return () => {
      cancelled = true;
    };
  }, []);

  function chooseMode(m: AnswerMode) {
    setAnswerMode(m);
    save(MODE_KEY, m);
  }

  function chooseModel(m: string) {
    setModel(m);
    save(MODEL_KEY, m);
  }

  // Load a conversation's history when the selection changes.
  useEffect(() => {
    if (conversationId === shownConversation.current) return;
    abortRef.current?.abort();
    shownConversation.current = conversationId;
    setMessages([]);
    if (!conversationId) return;
    let cancelled = false;
    setLoading(true);
    api
      .conversationMessages(conversationId)
      .then((c) => {
        if (cancelled || !c) return;
        setMessages(
          c.messages.map((m) =>
            m.role === "user"
              ? { id: nextId++, role: "user", text: m.content, mode: "ask" as Mode }
              : {
                  id: nextId++,
                  role: "answer",
                  result: { answer: m.content, confidence: m.confidence ?? 0, sources: m.sources, answerType: m.answerType, model: m.model },
                  messageId: m.id,
                  feedback: m.feedback,
                },
          ),
        );
      })
      .catch((err) => !cancelled && setMessages([{ id: nextId++, role: "error", text: onError(err) }]))
      .finally(() => !cancelled && setLoading(false));
    return () => {
      cancelled = true;
    };
  }, [conversationId, onError]);

  useEffect(() => {
    bottomRef.current?.scrollIntoView({ behavior: "smooth", block: "end" });
  }, [messages, busy]);

  // Grow the textarea with its content (up to the CSS max-height).
  useEffect(() => {
    const el = textareaRef.current;
    if (!el) return;
    el.style.height = "auto";
    el.style.height = `${el.scrollHeight}px`;
  }, [input]);

  function currentFilters() {
    if (scope) return { documentIds: [scope.id] };
    return category.trim() ? { category: category.trim() } : undefined;
  }

  async function streamAnswer(question: string, regenerate = false, editLast = false) {
    const filters = currentFilters();
    const id = nextId++;
    const controller = new AbortController();
    abortRef.current = controller;
    setMessages((m) => [...m, { id, role: "answer", streaming: true, result: { answer: "", confidence: 0, sources: [] } }]);
    const update = (fn: (msg: Extract<Message, { role: "answer" }>) => Partial<Extract<Message, { role: "answer" }>>) =>
      setMessages((m) => m.map((msg) => (msg.id === id && msg.role === "answer" ? { ...msg, ...fn(msg) } : msg)));
    try {
      const final = await api.askStream(question, (text) => update((msg) => ({ result: { ...msg.result, answer: msg.result.answer + text } })), {
        filters,
        signal: controller.signal,
        conversationId: shownConversation.current,
        regenerate,
        editLast,
        mode: scope ? "documents" : answerMode,
        model: options ? model : null,
        onConversation: (c) => {
          shownConversation.current = c.id;
          if (c.messageId) update(() => ({ messageId: c.messageId }));
          onConversation(c);
        },
      });
      update(() => ({ result: final, streaming: false }));
    } catch (err) {
      if (err instanceof DOMException && err.name === "AbortError") {
        update(() => ({ streaming: false, stopped: true }));
        return;
      }
      setMessages((m) => m.filter((msg) => msg.id !== id || (msg.role === "answer" && msg.result.answer)));
      update(() => ({ streaming: false }));
      throw err;
    } finally {
      abortRef.current = null;
    }
  }

  async function send(text: string) {
    const q = text.trim();
    if (!q || busy) return;
    setMessages((m) => [...m, { id: nextId++, role: "user", text: q, mode }]);
    setInput("");
    setBusy(true);
    try {
      if (mode === "ask") {
        await streamAnswer(q);
      } else {
        const hits = await api.search(q, 8, currentFilters());
        setMessages((m) => [...m, { id: nextId++, role: "results", hits, query: q }]);
      }
    } catch (err) {
      setMessages((m) => [...m, { id: nextId++, role: "error", text: onError(err) }]);
    } finally {
      setBusy(false);
    }
  }

  async function regenerate() {
    if (busy || !shownConversation.current) return;
    // Drop the last answer locally; the server drops it from the history too.
    setMessages((m) => {
      const last = m.length - 1;
      return last >= 0 && m[last].role === "answer" ? m.slice(0, last) : m;
    });
    setBusy(true);
    try {
      await streamAnswer("", true);
    } catch (err) {
      setMessages((m) => [...m, { id: nextId++, role: "error", text: onError(err) }]);
    } finally {
      setBusy(false);
    }
  }

  /** Replace the last question with an edited one and answer it again. */
  async function editLast(text: string) {
    const q = text.trim();
    if (!q || busy) return;
    const saved = !!shownConversation.current;
    setMessages((m) => {
      const at = m.map((x) => x.role).lastIndexOf("user");
      return [...(at >= 0 ? m.slice(0, at) : m), { id: nextId++, role: "user", text: q, mode: "ask" }];
    });
    setBusy(true);
    try {
      await streamAnswer(q, false, saved);
    } catch (err) {
      setMessages((m) => [...m, { id: nextId++, role: "error", text: onError(err) }]);
    } finally {
      setBusy(false);
    }
  }

  async function rate(id: number, messageId: string, rating: 1 | -1 | 0, note?: string) {
    const set = (feedback: number | null) =>
      setMessages((m) => m.map((msg) => (msg.id === id && msg.role === "answer" ? { ...msg, feedback } : msg)));
    set(rating || null);
    try {
      try {
        await api.rateMessage(messageId, rating, note);
      } catch {
        // The answer is saved just after the stream ends; retry once if we were faster.
        await new Promise((r) => setTimeout(r, 800));
        await api.rateMessage(messageId, rating, note);
      }
    } catch (err) {
      set(null);
      onError(err);
    }
  }

  function stop() {
    abortRef.current?.abort();
  }

  function onSubmit(e: FormEvent) {
    e.preventDefault();
    send(input);
  }

  function onKeyDown(e: KeyboardEvent<HTMLTextAreaElement>) {
    if (e.key === "Enter" && !e.shiftKey) {
      e.preventDefault();
      send(input);
    }
  }

  const lastAnswerId = [...messages].reverse().find((m) => m.role === "answer")?.id;
  const lastUser = [...messages].reverse().find((m) => m.role === "user");
  const editableId = lastUser?.role === "user" && lastUser.mode === "ask" ? lastUser.id : undefined;
  const streaming = busy && messages.length > 0 && messages[messages.length - 1].role === "answer";

  const modeInfo = ANSWER_MODES.find((m) => m.value === answerMode);
  const prettyName = userName ? userName.charAt(0).toUpperCase() + userName.slice(1) : "";

  return (
    <div className={`chat ${messages.length === 0 && !loading ? "empty-chat" : ""}`}>
      <div className="chat-scroll">
        {loading ? (
          <p className="muted center">Loading conversation…</p>
        ) : messages.length === 0 ? (
          <div className="welcome">
            <Logo size={48} />
            <h1>
              {scope ? "Ask about this document" : `${greeting()}${prettyName ? `, ${prettyName}` : ""}`}
            </h1>
            <p className="muted">
              {scope ? (
                <>
                  Answers come only from <strong>{scope.title}</strong>, with citations like <span className="cite static">1</span>.
                </>
              ) : answerMode === "general" ? (
                "Ask me anything. I remember the conversation, so you can ask follow-up questions."
              ) : (
                <>
                  Ask about your documents{answerMode === "auto" ? " or anything else" : ""}. Answers from your documents cite their sources like{" "}
                  <span className="cite static">1</span>.{canEdit ? " Add documents from the Documents tab." : ""}
                </>
              )}
            </p>
            <div className="examples">
              {(scope ? SCOPED_EXAMPLES : EXAMPLES[answerMode]).map((ex) => (
                <button key={ex.prompt} className="example" onClick={() => send(ex.prompt)}>
                  <span className="example-icon">
                    <Icon name={ex.icon} size={18} />
                  </span>
                  <span className="example-title">{ex.title}</span>
                  <span className="example-sub">{ex.sub}</span>
                </button>
              ))}
            </div>
          </div>
        ) : (
          messages.map((m) => (
            <MessageView
              key={m.id}
              message={m}
              canRegenerate={m.id === lastAnswerId && !busy && !!shownConversation.current}
              onRegenerate={regenerate}
              onEdit={m.id === editableId && !busy ? editLast : undefined}
              onRate={rate}
              onOpen={setPreview}
            />
          ))
        )}
        {busy && !streaming && (
          <div className="msg assistant">
            <BotAvatar />
            <div className="typing" aria-label="Thinking">
              <span />
              <span />
              <span />
            </div>
          </div>
        )}
        <div ref={bottomRef} />
      </div>

      {preview && <DocumentPreview {...preview} onClose={() => setPreview(null)} />}

      <form className="composer" onSubmit={onSubmit}>
        <div className="composer-box">
          {scope && (
            <div className="scope-chip" title="Answers come only from this document">
              <Icon name="doc" size={14} />
              <span className="scope-label">Asking about</span>
              <span className="scope-title">{scope.title}</span>
              {onClearScope && (
                <button type="button" className="icon-btn small" aria-label="Stop limiting to this document" title="Ask about all documents" onClick={onClearScope}>
                  <Icon name="close" size={13} />
                </button>
              )}
            </div>
          )}
          <textarea
            ref={textareaRef}
            rows={1}
            value={input}
            onChange={(e) => setInput(e.target.value)}
            onKeyDown={onKeyDown}
            placeholder={scope ? `Ask about ${scope.title}…` : mode === "ask" ? "Message VectorFlow…" : "Search your documents…"}
            aria-label="Message"
          />
          <div className="composer-bar">
            <div className="segmented" role="radiogroup" aria-label="Mode">
              <button type="button" role="radio" aria-checked={mode === "ask"} className={mode === "ask" ? "active" : ""} onClick={() => setMode("ask")}>
                <Icon name="chat" size={14} />
                Ask
              </button>
              <button type="button" role="radio" aria-checked={mode === "search"} className={mode === "search" ? "active" : ""} onClick={() => setMode("search")}>
                <Icon name="search" size={14} />
                Search
              </button>
            </div>
            {mode === "ask" && !scope && (
              <label className="pill" title={modeInfo?.hint}>
                <Icon name={MODE_ICON[answerMode]} size={14} />
                <select className="picker" value={answerMode} onChange={(e) => chooseMode(e.target.value as AnswerMode)} aria-label="Answer from">
                  {ANSWER_MODES.map((m) => (
                    <option key={m.value} value={m.value}>
                      {m.label}
                    </option>
                  ))}
                </select>
              </label>
            )}
            {mode === "ask" && options && options.models.length > 1 && (
              <label className="pill" title="Model">
                <Icon name="zap" size={14} />
                <select className="picker" value={model} onChange={(e) => chooseModel(e.target.value)} aria-label="Model">
                  {options.models.map((m) => (
                    <option key={m} value={m}>
                      {m}
                    </option>
                  ))}
                </select>
              </label>
            )}
            {!scope && (
            <label className={`pill filter-pill ${category.trim() ? "on" : ""}`} title="Only use documents in this category">
              <Icon name="filter" size={14} />
              <input className="filter" value={category} onChange={(e) => setCategory(e.target.value)} placeholder="Category" aria-label="Category filter" />
            </label>
            )}
            <span className="spacer" />
            {streaming ? (
              <button className="send-btn btn stop" type="button" onClick={stop} aria-label="Stop generating" title="Stop generating">
                <Icon name="stop" size={14} fill="currentColor" />
              </button>
            ) : (
              <button className="send-btn" type="submit" disabled={busy || !input.trim()} aria-label={mode === "ask" ? "Send" : "Search"} title={mode === "ask" ? "Send" : "Search"}>
                <Icon name={mode === "ask" ? "send" : "search"} size={18} strokeWidth={2.2} />
              </button>
            )}
          </div>
        </div>
        <p className="hint center">
          {scope ? "Only this document is used" : mode === "ask" ? modeInfo?.hint : "Hybrid keyword + meaning search"} · Shift+Enter for a new line
        </p>
      </form>
    </div>
  );
}

function BotAvatar() {
  return (
    <span className="bot-avatar">
      <Logo size={28} />
    </span>
  );
}

type RateFn = (id: number, messageId: string, rating: 1 | -1 | 0, note?: string) => void;

/** A document to preview: which one, and which passage to highlight. */
interface OpenDoc {
  documentId: string;
  title?: string;
  snippet?: string;
}

function DocLink({ doc, onOpen }: { doc: OpenDoc; onOpen: (d: OpenDoc) => void }) {
  if (!doc.documentId) return <strong>{doc.title}</strong>;
  return (
    <button type="button" className="doc-link" onClick={() => onOpen(doc)} title="Open the document at this passage">
      {doc.title}
    </button>
  );
}

function MessageView({
  message,
  canRegenerate,
  onRegenerate,
  onEdit,
  onRate,
  onOpen,
}: {
  message: Message;
  canRegenerate: boolean;
  onRegenerate: () => void;
  /** Set on the last question: edit it and ask again. */
  onEdit?: (text: string) => void;
  onRate: RateFn;
  onOpen: (d: OpenDoc) => void;
}) {
  switch (message.role) {
    case "user":
      return <UserMessage text={message.text} mode={message.mode} onEdit={onEdit} />;
    case "error":
      return (
        <div className="msg assistant">
          <BotAvatar />
          <div className="msg-body">
            <div className="bubble error-bubble">{message.text}</div>
          </div>
        </div>
      );
    case "answer":
      return (
        <AnswerView
          id={message.id}
          result={message.result}
          streaming={!!message.streaming}
          stopped={!!message.stopped}
          canRegenerate={canRegenerate}
          onRegenerate={onRegenerate}
          feedback={message.feedback ?? null}
          onOpen={onOpen}
          onRate={message.messageId ? (rating, note) => onRate(message.id, message.messageId!, rating, note) : undefined}
        />
      );
    case "results":
      return (
        <div className="msg assistant">
          <BotAvatar />
          <div className="msg-body">
            {message.hits.length === 0 ? (
              <p className="muted">No matching passages found.</p>
            ) : (
              <>
                <p className="muted small">
                  {message.hits.length} passage{message.hits.length === 1 ? "" : "s"} for “{message.query}”
                </p>
                <ol className="sources">
                  {message.hits.map((h) => (
                    <li key={h.id} className="source">
                      <div className="source-head">
                        <DocLink doc={{ documentId: h.documentId, title: h.title, snippet: h.snippet }} onOpen={onOpen} />
                        <Relevance value={h.score} />
                      </div>
                      <p>{h.snippet}</p>
                      {h.metadata?.category && <span className="chip">{h.metadata.category}</span>}
                    </li>
                  ))}
                </ol>
              </>
            )}
          </div>
        </div>
      );
  }
}

function UserMessage({ text, mode, onEdit }: { text: string; mode: Mode; onEdit?: (text: string) => void }) {
  const [editing, setEditing] = useState(false);
  const [draft, setDraft] = useState(text);
  const ref = useRef<HTMLTextAreaElement>(null);

  useEffect(() => {
    const el = ref.current;
    if (!editing || !el) return;
    el.style.height = "auto";
    el.style.height = `${el.scrollHeight}px`;
  }, [editing, draft]);

  function start() {
    setDraft(text);
    setEditing(true);
    window.setTimeout(() => {
      const el = ref.current;
      el?.focus();
      el?.setSelectionRange(el.value.length, el.value.length);
    });
  }

  function submit() {
    const q = draft.trim();
    if (!q || !onEdit) return;
    setEditing(false);
    if (q !== text.trim()) onEdit(q);
  }

  if (editing && onEdit) {
    return (
      <div className="msg user">
        <div className="edit-box">
          <textarea
            ref={ref}
            value={draft}
            rows={1}
            aria-label="Edit your question"
            onChange={(e) => setDraft(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === "Enter" && !e.shiftKey) {
                e.preventDefault();
                submit();
              } else if (e.key === "Escape") setEditing(false);
            }}
          />
          <div className="edit-actions">
            <button type="button" className="btn ghost small" onClick={() => setEditing(false)}>
              Cancel
            </button>
            <button type="button" className="btn primary small" disabled={!draft.trim()} onClick={submit}>
              Send
            </button>
          </div>
        </div>
      </div>
    );
  }

  return (
    <div className="msg user">
      {onEdit && (
        <button type="button" className="action edit-q" onClick={start} title="Edit question" aria-label="Edit question">
          <Icon name="edit" size={15} />
        </button>
      )}
      <div className="bubble">
        {mode === "search" && (
          <span className="mode-tag">
            <Icon name="search" size={12} /> search
          </span>
        )}
        {text}
      </div>
    </div>
  );
}

function AnswerView({
  id,
  result,
  streaming,
  stopped,
  canRegenerate,
  onRegenerate,
  feedback,
  onRate,
  onOpen,
}: {
  id: number;
  result: AskResult;
  streaming: boolean;
  stopped: boolean;
  canRegenerate: boolean;
  onRegenerate: () => void;
  feedback: number | null;
  onRate?: (rating: 1 | -1 | 0, note?: string) => void;
  onOpen: (d: OpenDoc) => void;
}) {
  const [highlight, setHighlight] = useState<number | null>(null);
  const [asking, setAsking] = useState(false);
  const [note, setNote] = useState("");
  const [thanked, setThanked] = useState(false);

  function thumb(rating: 1 | -1) {
    if (!onRate) return;
    if (feedback === rating) {
      onRate(0);
      setAsking(false);
      setThanked(false);
      return;
    }
    onRate(rating);
    setThanked(rating === 1);
    setAsking(rating === -1);
  }

  function sendNote() {
    if (onRate && note.trim()) onRate(-1, note.trim());
    setAsking(false);
    setNote("");
    setThanked(true);
  }
  const [copied, setCopied] = useState(false);
  const sourceId = (n: number) => `src-${id}-${n}`;

  function focusSource(n: number) {
    setHighlight(n);
    document.getElementById(sourceId(n))?.scrollIntoView({ behavior: "smooth", block: "nearest" });
    window.setTimeout(() => setHighlight(null), 1600);
  }

  async function copy() {
    try {
      await navigator.clipboard.writeText(result.answer.replace(/\s*\[\d+\]/g, ""));
      setCopied(true);
      window.setTimeout(() => setCopied(false), 1500);
    } catch {
      /* clipboard unavailable */
    }
  }

  // Sources the answer actually cites come first; the rest are tucked away.
  const cited = citedNumbers(result.answer, result.sources.length);
  const numbered = result.sources.map((s, i) => [s, i + 1] as const);
  const primary = cited.size ? numbered.filter(([, n]) => cited.has(n)) : numbered;
  const secondary = cited.size ? numbered.filter(([, n]) => !cited.has(n)) : [];

  const renderSource = ([s, n]: readonly [AskResult["sources"][number], number]) => (
    <li key={n} id={sourceId(n)} className={`source ${highlight === n ? "flash" : ""}`}>
      <div className="source-head">
        <span className="cite static">{n}</span>
        <DocLink doc={{ documentId: s.documentId, title: s.title, snippet: s.snippet }} onOpen={onOpen} />
        <Relevance value={s.relevance} />
      </div>
      <p>{s.snippet}</p>
    </li>
  );

  return (
    <div className="msg assistant">
      <BotAvatar />
      <div className="msg-body">
        {!streaming && result.answerType && <AnswerBadge type={result.answerType} model={result.model} />}
        <div className="answer">
          <Markdown text={result.answer} sourceCount={result.sources.length} onCite={focusSource} />
          {streaming && <span className="cursor" aria-hidden />}
          {stopped && <p className="muted small stopped">Stopped</p>}
        </div>
        {!streaming && result.sources.length > 0 && (
          <>
            <div className="answer-meta">
              <span className="sources-label">Sources</span>
              <span className="spacer" />
              <span className="muted small">Confidence</span>
              <Meter value={result.confidence} />
              <span className="small">{Math.round(result.confidence * 100)}%</span>
            </div>
            <ol className="sources">{primary.map(renderSource)}</ol>
            {secondary.length > 0 && (
              <details className="more-sources" open={highlight !== null && secondary.some(([, n]) => n === highlight)}>
                <summary>
                  {secondary.length} more retrieved passage{secondary.length === 1 ? "" : "s"}
                </summary>
                <ol className="sources">{secondary.map(renderSource)}</ol>
              </details>
            )}
          </>
        )}
        {!streaming && result.answer && (
          <div className="answer-actions">
            <button type="button" className="action" onClick={copy} title={copied ? "Copied" : "Copy"} aria-label="Copy">
              <Icon name={copied ? "check" : "copy"} size={16} />
              <span className="sr-only">{copied ? "Copied" : "Copy"}</span>
            </button>
            {canRegenerate && (
              <button type="button" className="action" onClick={onRegenerate} title="Regenerate" aria-label="Regenerate">
                <Icon name="refresh" size={16} />
                <span className="sr-only">Regenerate</span>
              </button>
            )}
            {onRate && (
              <>
                <button
                  type="button"
                  className={`action thumb ${feedback === 1 ? "on" : ""}`}
                  aria-label="Helpful"
                  aria-pressed={feedback === 1}
                  title="Helpful"
                  onClick={() => thumb(1)}
                >
                  <Icon name="up" size={16} />
                </button>
                <button
                  type="button"
                  className={`action thumb ${feedback === -1 ? "on" : ""}`}
                  aria-label="Not helpful"
                  aria-pressed={feedback === -1}
                  title="Not helpful"
                  onClick={() => thumb(-1)}
                >
                  <Icon name="down" size={16} />
                </button>
              </>
            )}
            {thanked && <span className="muted small">Thanks for the feedback</span>}
          </div>
        )}
        {asking && (
          <div className="feedback-note">
            <input
              value={note}
              maxLength={500}
              onChange={(e) => setNote(e.target.value)}
              onKeyDown={(e) => e.key === "Enter" && sendNote()}
              placeholder="What was wrong? (optional)"
              aria-label="What was wrong"
              autoFocus
            />
            <button type="button" className="btn small" onClick={sendNote} disabled={!note.trim()}>
              Send
            </button>
            <button type="button" className="link small" onClick={() => setAsking(false)}>
              Skip
            </button>
          </div>
        )}
      </div>
    </div>
  );
}

export function AnswerBadge({ type, model }: { type: "documents" | "general"; model?: string | null }) {
  return (
    <div className="answer-badges">
      <span className={`badge ${type}`} title={type === "documents" ? "Grounded in your documents, with citations" : "Answered from the model's general knowledge, not your documents"}>
        <Icon name={type === "documents" ? "doc" : "globe"} size={12} />
        {type === "documents" ? "From your documents" : "General knowledge"}
      </span>
      {model && <span className="badge model">{model}</span>}
    </div>
  );
}

function citedNumbers(text: string, sourceCount: number): Set<number> {
  const found = new Set<number>();
  for (const m of text.matchAll(/\[(\d+)\]/g)) {
    const n = Number(m[1]);
    if (n >= 1 && n <= sourceCount) found.add(n);
  }
  return found;
}

function Meter({ value }: { value: number }) {
  const pct = Math.max(0, Math.min(1, value)) * 100;
  const level = pct >= 75 ? "high" : pct >= 45 ? "mid" : "low";
  return (
    <span className="meter" role="meter" aria-valuemin={0} aria-valuemax={100} aria-valuenow={Math.round(pct)}>
      <span className={`meter-fill ${level}`} style={{ width: `${pct}%` }} />
    </span>
  );
}

function Relevance({ value }: { value: number }) {
  return <span className="relevance">{(value * 100).toFixed(0)}% match</span>;
}
