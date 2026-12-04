import { useEffect, useState, type FormEvent } from "react";
import { api, type PublicConfig, type User } from "../api";
import Icon, { Logo } from "./Icons";

interface Props {
  onAuthenticated: (token: string, user: User) => void;
}

export default function AuthScreen({ onAuthenticated }: Props) {
  const [mode, setMode] = useState<"login" | "register">("login");
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  // Until the server answers, behave like a private deployment: no demo shortcuts.
  const [config, setConfig] = useState<PublicConfig>({
    demoAccounts: false,
    registration: true,
  });

  useEffect(() => {
    api.publicConfig().then((c) => {
      if (!c) return;
      setConfig(c);
      if (!c.registration) setMode("login");
    });
  }, []);

  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    setBusy(true);
    try {
      const res =
        mode === "login"
          ? await api.login(email, password)
          : await api.register(email, password);
      onAuthenticated(res.token, res.user);
    } catch (err) {
      setError(err instanceof Error ? err.message : "Request failed");
    } finally {
      setBusy(false);
    }
  }

  function fillDemo(which: "editor" | "admin") {
    setMode("login");
    setEmail(`${which}@vectorflow.dev`);
    setPassword(`${which}123`);
  }

  return (
    <div className="auth-page">
      <section className="auth-hero" aria-hidden>
        <div className="brand big">
          <Logo size={40} />
          VectorFlow
        </div>
        <div className="hero-copy">
          <h1>
            Answers from your documents,
            <br />
            <span className="grad">with the sources to prove it.</span>
          </h1>
          <p>
            Upload handbooks, policies and notes. Ask in plain language and get
            streamed answers that cite the exact passage, or switch to general
            knowledge for everything else.
          </p>
        </div>
        <div className="hero-card">
          <div className="hero-q">How long does the on-call rotation last?</div>
          <div className="hero-a">
            <span className="hero-badge">
              <Icon name="doc" size={12} /> From your documents
            </span>
            <p>
              Each rotation lasts seven days, with handovers every Monday at
              10:00 <span className="cite static">1</span>
            </p>
            <div className="hero-src">
              <span className="cite static">1</span> Engineering Handbook · 92%
              match
            </div>
          </div>
        </div>
        <ul className="hero-points">
          <li>
            <Icon name="search" size={16} /> Hybrid keyword + meaning search
          </li>
          <li>
            <Icon name="shield" size={16} /> Role-based access and private chats
          </li>
          <li>
            <Icon name="zap" size={16} /> Streaming answers with citations
          </li>
        </ul>
      </section>

      <section className="auth-side">
        <div className="auth-card">
          <div className="brand big only-narrow-auth">
            <Logo size={36} />
            VectorFlow
          </div>
          <h2 className="auth-title">
            {mode === "login" ? "Welcome back" : "Create your account"}
          </h2>
          <p className="muted tagline">
            {mode === "login"
              ? "Sign in to continue to VectorFlow."
              : "Start asking questions about your documents."}
          </p>

          {config.registration && (
            <div className="tabs" role="tablist">
              <button
                role="tab"
                aria-selected={mode === "login"}
                className={mode === "login" ? "active" : ""}
                onClick={() => setMode("login")}
              >
                Sign in
              </button>
              <button
                role="tab"
                aria-selected={mode === "register"}
                className={mode === "register" ? "active" : ""}
                onClick={() => setMode("register")}
              >
                Create account
              </button>
            </div>
          )}

          <form onSubmit={submit} className="form">
            <label>
              Email
              <input
                type="email"
                autoComplete="email"
                required
                value={email}
                onChange={(e) => setEmail(e.target.value)}
              />
            </label>
            <label>
              Password
              <input
                type="password"
                autoComplete={
                  mode === "login" ? "current-password" : "new-password"
                }
                required
                minLength={mode === "register" ? 8 : undefined}
                value={password}
                onChange={(e) => setPassword(e.target.value)}
              />
            </label>
            {mode === "register" && (
              <p className="hint">
                At least 8 characters, with a letter and a number. New accounts
                can search and ask; an admin can grant upload rights.
              </p>
            )}
            {error && <div className="alert error">{error}</div>}
            <button className="btn primary" type="submit" disabled={busy}>
              {busy
                ? "Please wait…"
                : mode === "login"
                  ? "Sign in"
                  : "Create account"}
            </button>
          </form>

          {config.demoAccounts ? (
            <div className="demo">
              <span className="muted">Try a demo account:</span>
              <button className="link" onClick={() => fillDemo("editor")}>
                editor
              </button>
              <button className="link" onClick={() => fillDemo("admin")}>
                admin
              </button>
            </div>
          ) : (
            !config.registration && (
              <p className="demo muted">
                Need an account? Ask your administrator.
              </p>
            )
          )}
        </div>
      </section>
    </div>
  );
}
