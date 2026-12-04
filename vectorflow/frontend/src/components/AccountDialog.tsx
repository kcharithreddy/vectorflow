import { useEffect, useState, type FormEvent } from "react";
import { api, type User } from "../api";

interface Props {
  user: User;
  onClose: () => void;
  /** The new token after a password change (other sessions are signed out). */
  onPasswordChanged: (token: string, user: User) => void;
  onError: (err: unknown) => string;
}

/** Account settings: who you are, and changing your password. */
export default function AccountDialog({ user, onClose, onPasswordChanged, onError }: Props) {
  const [current, setCurrent] = useState("");
  const [next, setNext] = useState("");
  const [repeat, setRepeat] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [done, setDone] = useState(false);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => e.key === "Escape" && !busy && onClose();
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [busy, onClose]);

  const mismatch = repeat.length > 0 && next !== repeat;

  async function submit(e: FormEvent) {
    e.preventDefault();
    if (next !== repeat) return;
    setBusy(true);
    setError(null);
    try {
      const r = await api.changePassword(current, next);
      onPasswordChanged(r.token, r.user);
      setDone(true);
      setCurrent("");
      setNext("");
      setRepeat("");
    } catch (err) {
      setError(onError(err));
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="modal-backdrop" onMouseDown={(e) => e.target === e.currentTarget && !busy && onClose()}>
      <form className="modal form narrow" role="dialog" aria-modal="true" aria-labelledby="account-title" onSubmit={submit}>
        <h2 id="account-title">Account settings</h2>
        <div className="account-who">
          <span className="avatar" aria-hidden>
            {user.email.charAt(0).toUpperCase()}
          </span>
          <div>
            <div className="user-email">{user.email}</div>
            <span className={`role role-${user.role.toLowerCase()}`}>{user.role.toLowerCase()}</span>
          </div>
        </div>
        <h3 className="section-title">Change password</h3>
        <label>
          Current password
          <input type="password" required autoComplete="current-password" value={current} onChange={(e) => setCurrent(e.target.value)} />
        </label>
        <label>
          New password
          <input type="password" required minLength={8} autoComplete="new-password" value={next} onChange={(e) => setNext(e.target.value)} />
          <span className="muted small">8+ characters with a letter and a number.</span>
        </label>
        <label>
          Repeat new password
          <input
            type="password"
            required
            autoComplete="new-password"
            value={repeat}
            aria-invalid={mismatch}
            onChange={(e) => setRepeat(e.target.value)}
          />
          {mismatch && <span className="field-error">The passwords don't match</span>}
        </label>
        {error && <div className="alert error">{error}</div>}
        {done && (
          <div className="alert success" role="status">
            Password changed. You're still signed in here; other devices were signed out.
          </div>
        )}
        <div className="modal-actions">
          <button type="button" className="btn ghost" onClick={onClose} disabled={busy}>
            {done ? "Done" : "Cancel"}
          </button>
          <button type="submit" className="btn primary" disabled={busy || !current || !next || mismatch}>
            {busy ? "Saving…" : "Change password"}
          </button>
        </div>
      </form>
    </div>
  );
}
