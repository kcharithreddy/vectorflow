import { useEffect, useState } from "react";
import { api, shareUrl, type Conversation } from "../api";

interface Props {
  conversation: Conversation;
  onChange: (c: Conversation) => void;
  onClose: () => void;
  onError: (err: unknown) => string;
}

/** Create, copy, refresh or turn off a conversation's read-only link. */
export default function ShareDialog({ conversation, onChange, onClose, onError }: Props) {
  const [busy, setBusy] = useState(false);
  const [copied, setCopied] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const token = conversation.shareToken;

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => e.key === "Escape" && !busy && onClose();
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [busy, onClose]);

  async function run(action: () => Promise<Conversation>) {
    setBusy(true);
    setError(null);
    try {
      onChange(await action());
      setCopied(false);
    } catch (err) {
      setError(onError(err));
    } finally {
      setBusy(false);
    }
  }

  async function copy() {
    if (!token) return;
    try {
      await navigator.clipboard.writeText(shareUrl(token));
      setCopied(true);
    } catch {
      /* clipboard unavailable: the link is selectable */
    }
  }

  return (
    <div className="modal-backdrop" onMouseDown={(e) => e.target === e.currentTarget && !busy && onClose()}>
      <div className="modal share" role="dialog" aria-modal="true" aria-labelledby="share-title">
        <h2 id="share-title">Share “{conversation.title}”</h2>
        {token ? (
          <>
            <p className="muted small">
              Anyone with this link can read the conversation as it was on {new Date(conversation.sharedAt ?? "").toLocaleString()}, without
              signing in. Messages you send later are not shared until you update the link. Ratings and notes stay private.
            </p>
            <div className="share-link">
              <input readOnly value={shareUrl(token)} aria-label="Share link" onFocus={(e) => e.target.select()} />
              <button type="button" className="btn primary small" onClick={copy}>
                {copied ? "✓ Copied" : "Copy link"}
              </button>
            </div>
            <div className="modal-actions">
              <button type="button" className="btn ghost danger-text" disabled={busy} onClick={() => run(() => api.unshareConversation(conversation.id))}>
                Stop sharing
              </button>
              <button type="button" className="btn ghost" disabled={busy} onClick={() => run(() => api.shareConversation(conversation.id))}>
                Update link to now
              </button>
              <button type="button" className="btn" onClick={onClose} disabled={busy}>
                Done
              </button>
            </div>
          </>
        ) : (
          <>
            <p className="muted small">
              Create a read-only link to this conversation. People with the link can read the questions, answers and cited passages, without
              signing in. You can turn the link off at any time.
            </p>
            <div className="modal-actions">
              <button type="button" className="btn ghost" onClick={onClose} disabled={busy}>
                Cancel
              </button>
              <button type="button" className="btn primary" disabled={busy} onClick={() => run(() => api.shareConversation(conversation.id))}>
                {busy ? "Creating…" : "Create link"}
              </button>
            </div>
          </>
        )}
        {error && <p className="alert error">{error}</p>}
      </div>
    </div>
  );
}
