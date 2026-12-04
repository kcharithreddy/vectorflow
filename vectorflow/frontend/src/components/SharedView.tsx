import { useEffect, useState } from "react";
import { api, toSource, type SharedConversation } from "../api";
import { AnswerBadge } from "./ChatPanel";
import { Logo } from "./Icons";
import Markdown from "./Markdown";

/** Public, read-only page for a shared conversation. */
export default function SharedView({ token }: { token: string }) {
  const [chat, setChat] = useState<SharedConversation | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    api
      .shared(token)
      .then((c) => {
        setChat(c);
        document.title = `${c.title} · VectorFlow`;
      })
      .catch((e) => setError(e instanceof Error ? e.message : "Could not load this conversation."));
  }, [token]);

  return (
    <div className="app shared-page">
      <header className="topbar">
        <a className="brand" href="/">
          <Logo />
          <span className="brand-name">VectorFlow</span>
        </a>
        <div className="topbar-right">
          <a className="btn primary small" href="/">
            Try VectorFlow
          </a>
        </div>
      </header>
      <main className="shared-main">
        {error ? (
          <div className="shared-empty">
            <h1>Link unavailable</h1>
            <p className="muted">{error}</p>
          </div>
        ) : !chat ? (
          <p className="muted center">Loading…</p>
        ) : (
          <>
            <div className="shared-head">
              <h1>{chat.title}</h1>
              <p className="muted small">
                Shared conversation · snapshot from {new Date(chat.sharedAt).toLocaleString()} · read-only
              </p>
            </div>
            {chat.messages.map((m, i) =>
              m.role === "user" ? (
                <div key={i} className="msg user">
                  <div className="bubble">{m.content}</div>
                </div>
              ) : (
                <SharedAnswer key={i} message={m} />
              ),
            )}
          </>
        )}
      </main>
    </div>
  );
}

function SharedAnswer({ message }: { message: SharedConversation["messages"][number] }) {
  const sources = message.sources.map(toSource);
  return (
    <div className="msg assistant">
      <span className="bot-avatar">
        <Logo size={28} />
      </span>
      <div className="msg-body">
        {message.answerType && <AnswerBadge type={message.answerType} model={message.model} />}
        <div className="answer">
          <Markdown text={message.content} sourceCount={sources.length} onCite={() => undefined} />
        </div>
        {sources.length > 0 && (
          <ol className="sources">
            {sources.map((s, n) => (
              <li key={n} className="source">
                <div className="source-head">
                  <span className="cite static">{n + 1}</span>
                  <strong>{s.title}</strong>
                </div>
                <p>{s.snippet}</p>
              </li>
            ))}
          </ol>
        )}
      </div>
    </div>
  );
}
