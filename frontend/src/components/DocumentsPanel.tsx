import Icon from "./Icons";
import { useEffect, useState } from "react";
import { api, type DocumentItem, type User } from "../api";
import AddDocumentModal from "./AddDocumentModal";
import DocumentPreview from "./DocumentPreview";

interface Props {
  user: User;
  canEdit: boolean;
  version: number;
  onChanged: () => void;
  /** Start a chat limited to this document. */
  onAsk: (doc: { id: string; title: string }) => void;
  onError: (err: unknown) => string;
}

export default function DocumentsPanel({ user, canEdit, version, onChanged, onAsk, onError }: Props) {
  const [docs, setDocs] = useState<DocumentItem[]>([]);
  const [total, setTotal] = useState(0);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [mineOnly, setMineOnly] = useState(false);
  const [adding, setAdding] = useState(false);
  const [deleting, setDeleting] = useState<string | null>(null);
  const [open, setOpen] = useState<DocumentItem | null>(null);
  const [poll, setPoll] = useState(0);
  const processing = docs.some((d) => d.status === "PROCESSING");

  // While something is being embedded in the background, refresh the list every 2 s.
  useEffect(() => {
    if (!processing) return;
    const timer = window.setTimeout(() => setPoll((n) => n + 1), 2000);
    return () => window.clearTimeout(timer);
  }, [processing, docs]);

  useEffect(() => {
    let cancelled = false;
    if (poll === 0) setLoading(true);
    api
      .documents(1, 100, mineOnly)
      .then((page) => {
        if (cancelled) return;
        setDocs(page.items);
        setTotal(page.totalCount);
        setError(null);
      })
      .catch((err) => !cancelled && setError(onError(err)))
      .finally(() => !cancelled && setLoading(false));
    return () => {
      cancelled = true;
    };
  }, [version, mineOnly, poll, onError]);

  async function remove(doc: DocumentItem) {
    if (!confirm(`Delete "${doc.title}"? This removes it from search.`)) return;
    setDeleting(doc.id);
    try {
      await api.deleteDocument(doc.id);
      onChanged();
    } catch (err) {
      setError(onError(err));
    } finally {
      setDeleting(null);
    }
  }

  const canDelete = (d: DocumentItem) => user.role === "ADMIN" || (user.role === "EDITOR" && d.ownerEmail === user.email);

  return (
    <div className="docs">
      <div className="docs-header">
        <h2>
          Documents <span className="count">{total}</span>
        </h2>
        {canEdit && (
          <button className="btn primary small" onClick={() => setAdding(true)}>
            + Add
          </button>
        )}
      </div>

      <label className="toggle">
        <input type="checkbox" checked={mineOnly} onChange={(e) => setMineOnly(e.target.checked)} />
        Only mine
      </label>

      {error && <div className="alert error">{error}</div>}

      {loading && docs.length === 0 ? (
        <p className="muted pad">Loading…</p>
      ) : docs.length === 0 ? (
        <div className="empty pad">
          <p>No documents yet.</p>
          {canEdit ? <p className="muted">Click “+ Add” to upload your first one.</p> : <p className="muted">Ask an editor to add some.</p>}
        </div>
      ) : (
        <ul className="doc-list">
          {docs.map((d) => (
            <li key={d.id} className="doc-item">
              <span className="doc-icon" aria-hidden>
                <Icon name="doc" size={16} />
              </span>
              <div className="doc-main">
                <button type="button" className="doc-title doc-link" title={`Open ${d.title}`} onClick={() => setOpen(d)}>
                  {d.title}
                </button>
                <span className="doc-meta">
                  {d.status === "PROCESSING" ? (
                    <span className="status status-processing" role="status">
                      <span className="spinner" aria-hidden /> Processing…
                    </span>
                  ) : (
                    <>
                      <span className={`status status-${d.status.toLowerCase()}`}>{d.status.toLowerCase()}</span>
                      {d.status === "COMPLETED" && `${d.chunkCount} chunk${d.chunkCount === 1 ? "" : "s"}`}
                    </>
                  )}
                  {d.metadata?.category && <span className="chip">{d.metadata.category}</span>}
                </span>
                {d.status === "FAILED" && d.statusMessage && <span className="doc-error">{d.statusMessage}</span>}
              </div>
              {d.status === "COMPLETED" && (
                <button className="icon-btn" title="Ask about this document" aria-label={`Ask about ${d.title}`} onClick={() => onAsk({ id: d.id, title: d.title })}>
                  <Icon name="chat" size={15} />
                </button>
              )}
              {canDelete(d) && (
                <button className="icon-btn danger" aria-label={`Delete ${d.title}`} disabled={deleting === d.id} onClick={() => remove(d)}>
                  {deleting === d.id ? "…" : <Icon name="trash" size={15} />}
                </button>
              )}
            </li>
          ))}
        </ul>
      )}

      {open && (
        <DocumentPreview
          documentId={open.id}
          title={open.title}
          onClose={() => setOpen(null)}
          onAsk={() => {
            setOpen(null);
            onAsk({ id: open.id, title: open.title });
          }}
        />
      )}

      {adding && (
        <AddDocumentModal
          onClose={() => setAdding(false)}
          onAdded={() => {
            setAdding(false);
            onChanged();
          }}
          onError={onError}
        />
      )}
    </div>
  );
}
