import { useEffect, useRef, useState } from "react";
import { api, type DocumentContent } from "../api";
import Icon from "./Icons";

interface Props {
  documentId: string;
  /** Title to show while loading. */
  title?: string;
  /** Snippet of the cited passage; the chunk containing it is highlighted and scrolled into view. */
  snippet?: string;
  onClose: () => void;
  /** Shows an "Ask about this document" button. */
  onAsk?: () => void;
}

const norm = (s: string) => s.replace(/\s+/g, " ").trim().toLowerCase();

/**
 * Chunks overlap (the tail of one is repeated at the start of the next) so that
 * retrieval never cuts a sentence in half. Returns, per chunk, how many leading
 * characters repeat the previous chunk.
 */
export function overlaps(chunks: string[]): number[] {
  return chunks.map((text, i) => {
    if (i === 0) return 0;
    const tail = chunks[i - 1].slice(-1500);
    const head = text.slice(0, 40);
    if (head.length < 20) return 0;
    // Repetitive text can contain the head many times; the overlap is the
    // occurrence after which the rest of the tail matches the chunk's start.
    for (let at = tail.indexOf(head); at !== -1; at = tail.indexOf(head, at + 1)) {
      const n = tail.length - at;
      if (text.slice(0, n) === tail.slice(at)) return n;
    }
    return 0;
  });
}

/**
 * The document as readable passages without the repeated overlaps. The highlighted
 * chunk is kept whole (its overlap is trimmed from the previous passage instead),
 * so the highlight covers exactly what was cited.
 */
export function readablePassages(chunks: string[], hit = -1): string[] {
  const ov = overlaps(chunks);
  const parts = chunks.map((text, i) => (i === hit ? text : text.slice(ov[i])));
  if (hit > 0 && ov[hit] > 0) {
    const prev = parts[hit - 1];
    parts[hit - 1] = prev.slice(0, Math.max(0, prev.length - ov[hit]));
  }
  return parts;
}

/** Index of the chunk that contains the cited snippet, or -1. */
export function findPassage(chunks: string[], snippet?: string): number {
  if (!snippet) return -1;
  const needle = norm(snippet.replace(/\.\.\.$|…$/, "")).slice(0, 120);
  if (!needle) return -1;
  // Snippets are taken from the start of a chunk, and that start also appears in the
  // previous chunk's overlapping tail, so prefer the chunk that begins with it.
  const normalized = chunks.map(norm);
  const starts = normalized.findIndex((c) => c.startsWith(needle));
  return starts !== -1 ? starts : normalized.findIndex((c) => c.includes(needle));
}

export default function DocumentPreview({ documentId, title, snippet, onClose, onAsk }: Props) {
  const [doc, setDoc] = useState<DocumentContent | null>(null);
  const [error, setError] = useState<string | null>(null);
  const hitRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    let cancelled = false;
    api
      .documentContent(documentId)
      .then((d) => !cancelled && (d ? setDoc(d) : setError("This document no longer exists.")))
      .catch((e) => !cancelled && setError(e instanceof Error ? e.message : "Could not load the document."));
    return () => {
      cancelled = true;
    };
  }, [documentId]);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => e.key === "Escape" && onClose();
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [onClose]);

  const raw = doc ? doc.chunks.map((c) => c.text) : [];
  const hit = findPassage(raw, snippet);
  const parts = readablePassages(raw, hit);

  useEffect(() => {
    hitRef.current?.scrollIntoView({ block: "center" });
  }, [doc]);

  return (
    <div className="modal-backdrop" onMouseDown={(e) => e.target === e.currentTarget && onClose()}>
      <div className="modal preview" role="dialog" aria-modal="true" aria-labelledby="preview-title">
        <div className="preview-head">
          <div>
            <h2 id="preview-title">{doc?.title ?? title ?? "Document"}</h2>
            {doc && (
              <p className="muted small">
                {doc.chunks.length} passage{doc.chunks.length === 1 ? "" : "s"}
                {doc.metadata?.category ? ` · ${doc.metadata.category}` : ""}
                {doc.metadata?.tags?.length ? ` · ${doc.metadata.tags.join(", ")}` : ""}
                {hit >= 0 ? " · cited passage highlighted" : ""}
              </p>
            )}
          </div>
          <div className="preview-actions">
            {onAsk && doc && (
              <button type="button" className="btn primary small" onClick={onAsk}>
                <Icon name="chat" size={15} /> Ask about this document
              </button>
            )}
            <button type="button" className="icon-btn" aria-label="Close preview" onClick={onClose}>
              <Icon name="close" />
            </button>
          </div>
        </div>
        <div className="preview-body">
          {error ? (
            <p className="alert error">{error}</p>
          ) : !doc ? (
            <p className="muted">Loading…</p>
          ) : (
            parts.map((text, i) => (
              <div key={i} ref={i === hit ? hitRef : undefined} className={`passage ${i === hit ? "hit" : ""}`}>
                {text}
              </div>
            ))
          )}
        </div>
      </div>
    </div>
  );
}
