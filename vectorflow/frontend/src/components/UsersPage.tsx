import { useEffect, useState, type FormEvent } from "react";
import { api, type AccountWithPassword, type Role, type User, type UserAccount } from "../api";
import Icon from "./Icons";

const ROLES: { value: Role; label: string; hint: string }[] = [
  { value: "VIEWER", label: "Viewer", hint: "Asks questions and reads documents" },
  { value: "EDITOR", label: "Editor", hint: "Also adds documents and deletes their own" },
  { value: "ADMIN", label: "Admin", hint: "Everything, including users and usage" },
];

function when(iso: string | null): string {
  if (!iso) return "Never";
  const d = new Date(iso);
  const days = Math.floor((Date.now() - d.getTime()) / 86_400_000);
  if (days <= 0) return "Today";
  if (days === 1) return "Yesterday";
  if (days < 30) return `${days} days ago`;
  return d.toLocaleDateString();
}

/** Admin-only: create accounts, change roles, reset passwords, delete accounts. */
export default function UsersPage({ me, onError }: { me: User; onError: (err: unknown) => string }) {
  const [users, setUsers] = useState<UserAccount[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [filter, setFilter] = useState("");
  const [creating, setCreating] = useState(false);
  const [secret, setSecret] = useState<{ title: string; result: AccountWithPassword } | null>(null);
  const [busy, setBusy] = useState<string | null>(null);

  useEffect(() => {
    let cancelled = false;
    api
      .users()
      .then((u) => !cancelled && (setUsers(u), setError(null)))
      .catch((e) => !cancelled && setError(onError(e)));
    return () => {
      cancelled = true;
    };
  }, [onError]);

  async function run(id: string, action: () => Promise<void>) {
    setBusy(id);
    setError(null);
    try {
      await action();
    } catch (e) {
      setError(onError(e));
    } finally {
      setBusy(null);
    }
  }

  const changeRole = (u: UserAccount, role: Role) =>
    run(u.id, async () => {
      await api.assignRole(u.id, role);
      setUsers((list) => list?.map((x) => (x.id === u.id ? { ...x, role } : x)) ?? null);
    });

  const reset = (u: UserAccount) => {
    if (!window.confirm(`Reset the password of ${u.email}? They are signed out everywhere and need the new temporary password to sign in.`)) return;
    run(u.id, async () => setSecret({ title: "Password reset", result: await api.resetUserPassword(u.id) }));
  };

  const remove = (u: UserAccount) => {
    if (!window.confirm(`Delete ${u.email}? Their chats are deleted. Documents they added stay available.`)) return;
    run(u.id, async () => {
      await api.deleteUser(u.id);
      setUsers((list) => list?.filter((x) => x.id !== u.id) ?? null);
    });
  };

  const q = filter.trim().toLowerCase();
  const shown = users?.filter((u) => !q || u.email.toLowerCase().includes(q) || u.role.toLowerCase().includes(q)) ?? [];
  const counts = ROLES.map((r) => [r.label, users?.filter((u) => u.role === r.value).length ?? 0] as const);

  return (
    <div className="dashboard users-page">
      <div className="dash-head">
        <div>
          <h1>Users</h1>
          <p className="muted small">
            {users ? `${users.length} account${users.length === 1 ? "" : "s"} · ${counts.map(([l, n]) => `${n} ${l.toLowerCase()}${n === 1 ? "" : "s"}`).join(" · ")}` : "Accounts and what they can do."}
          </p>
        </div>
        <button className="btn primary" onClick={() => setCreating(true)}>
          <Icon name="plus" size={16} /> Add user
        </button>
      </div>

      {error && <p className="alert error">{error}</p>}

      <div className="card users-card">
        <label className="users-search">
          <Icon name="search" size={16} />
          <input value={filter} onChange={(e) => setFilter(e.target.value)} placeholder="Search by email or role" aria-label="Search users" />
        </label>
        {!users ? (
          !error && <p className="muted">Loading…</p>
        ) : shown.length === 0 ? (
          <p className="muted">No users match “{filter}”.</p>
        ) : (
          <div className="table-wrap">
            <table className="users-table">
              <thead>
                <tr>
                  <th>User</th>
                  <th>Role</th>
                  <th className="hide-narrow">Last sign-in</th>
                  <th className="hide-narrow num">Chats</th>
                  <th className="hide-narrow num">Docs</th>
                  <th>
                    <span className="sr-only">Actions</span>
                  </th>
                </tr>
              </thead>
              <tbody>
                {shown.map((u) => {
                  const self = u.id === me.id;
                  return (
                    <tr key={u.id} aria-busy={busy === u.id}>
                      <td>
                        <div className="user-cell">
                          <span className="avatar small" aria-hidden>
                            {u.email.charAt(0).toUpperCase()}
                          </span>
                          <span className="user-cell-text">
                            <span className="user-email" title={u.email}>
                              {u.email}
                            </span>
                            <span className="muted small">{self ? "You" : `Joined ${when(u.createdAt).toLowerCase()}`}</span>
                          </span>
                        </div>
                      </td>
                      <td>
                        <select
                          className="role-select"
                          value={u.role}
                          disabled={self || busy === u.id}
                          title={self ? "You can't change your own role" : ROLES.find((r) => r.value === u.role)?.hint}
                          aria-label={`Role of ${u.email}`}
                          onChange={(e) => changeRole(u, e.target.value as Role)}
                        >
                          {ROLES.map((r) => (
                            <option key={r.value} value={r.value}>
                              {r.label}
                            </option>
                          ))}
                        </select>
                      </td>
                      <td className="hide-narrow muted small">{when(u.lastLoginAt)}</td>
                      <td className="hide-narrow num">{u.conversationCount}</td>
                      <td className="hide-narrow num">{u.documentCount}</td>
                      <td className="row-actions">
                        {!self && (
                          <>
                            <button className="icon-btn small" title="Reset password" aria-label={`Reset password of ${u.email}`} disabled={busy === u.id} onClick={() => reset(u)}>
                              <Icon name="key" size={16} />
                            </button>
                            <button className="icon-btn small danger" title="Delete user" aria-label={`Delete ${u.email}`} disabled={busy === u.id} onClick={() => remove(u)}>
                              <Icon name="trash" size={16} />
                            </button>
                          </>
                        )}
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        )}
      </div>

      {creating && (
        <CreateUserDialog
          onClose={() => setCreating(false)}
          onError={onError}
          onCreated={(result) => {
            setCreating(false);
            setUsers((list) => [result.user, ...(list ?? [])]);
            if (result.temporaryPassword) setSecret({ title: "User added", result });
          }}
        />
      )}
      {secret && <PasswordDialog title={secret.title} result={secret.result} onClose={() => setSecret(null)} />}
    </div>
  );
}

function useEscape(onClose: () => void, enabled = true) {
  useEffect(() => {
    if (!enabled) return;
    const onKey = (e: KeyboardEvent) => e.key === "Escape" && onClose();
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [onClose, enabled]);
}

function CreateUserDialog({
  onClose,
  onCreated,
  onError,
}: {
  onClose: () => void;
  onCreated: (r: AccountWithPassword) => void;
  onError: (err: unknown) => string;
}) {
  const [email, setEmail] = useState("");
  const [role, setRole] = useState<Role>("VIEWER");
  const [choose, setChoose] = useState(false);
  const [password, setPassword] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  useEscape(onClose, !busy);

  async function submit(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      onCreated(await api.createUser(email.trim(), role, choose ? password : undefined));
    } catch (err) {
      setError(onError(err));
      setBusy(false);
    }
  }

  return (
    <div className="modal-backdrop" onMouseDown={(e) => e.target === e.currentTarget && !busy && onClose()}>
      <form className="modal form narrow" role="dialog" aria-modal="true" aria-labelledby="create-user-title" onSubmit={submit}>
        <h2 id="create-user-title">Add a user</h2>
        <label>
          Email
          <input type="email" required autoFocus value={email} onChange={(e) => setEmail(e.target.value)} placeholder="name@company.com" />
        </label>
        <fieldset className="role-choice">
          <legend>Role</legend>
          {ROLES.map((r) => (
            <label key={r.value} className={`role-option ${role === r.value ? "on" : ""}`}>
              <input type="radio" name="role" value={r.value} checked={role === r.value} onChange={() => setRole(r.value)} />
              <span>
                <strong>{r.label}</strong>
                <span className="muted small">{r.hint}</span>
              </span>
            </label>
          ))}
        </fieldset>
        <label className="toggle">
          <input type="checkbox" checked={choose} onChange={(e) => setChoose(e.target.checked)} />
          Set the password myself
        </label>
        {choose ? (
          <label>
            Password
            <input type="password" required minLength={8} autoComplete="new-password" value={password} onChange={(e) => setPassword(e.target.value)} />
            <span className="muted small">8+ characters with a letter and a number.</span>
          </label>
        ) : (
          <p className="muted small">A temporary password is generated and shown once. They can change it in Account settings.</p>
        )}
        {error && <div className="alert error">{error}</div>}
        <div className="modal-actions">
          <button type="button" className="btn ghost" onClick={onClose} disabled={busy}>
            Cancel
          </button>
          <button type="submit" className="btn primary" disabled={busy || !email.trim()}>
            {busy ? "Adding…" : "Add user"}
          </button>
        </div>
      </form>
    </div>
  );
}

function PasswordDialog({ title, result, onClose }: { title: string; result: AccountWithPassword; onClose: () => void }) {
  const [copied, setCopied] = useState(false);
  useEscape(onClose);

  async function copy() {
    try {
      await navigator.clipboard.writeText(result.temporaryPassword ?? "");
      setCopied(true);
    } catch {
      /* clipboard unavailable: the field is selectable */
    }
  }

  return (
    <div className="modal-backdrop">
      <div className="modal narrow" role="dialog" aria-modal="true" aria-labelledby="password-title">
        <h2 id="password-title">{title}</h2>
        <p className="muted small">
          Give this temporary password to <strong>{result.user.email}</strong>. It is shown only now; they can change it in Account settings after signing in.
        </p>
        <div className="share-link">
          <input readOnly className="mono" value={result.temporaryPassword ?? ""} aria-label="Temporary password" onFocus={(e) => e.target.select()} />
          <button type="button" className="btn primary small" onClick={copy}>
            <Icon name={copied ? "check" : "copy"} size={15} /> {copied ? "Copied" : "Copy"}
          </button>
        </div>
        <div className="modal-actions">
          <button type="button" className="btn" onClick={onClose}>
            Done
          </button>
        </div>
      </div>
    </div>
  );
}
