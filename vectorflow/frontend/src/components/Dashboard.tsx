import { useEffect, useState } from "react";
import { api, type LabelCount, type UsageStats } from "../api";

const RANGES = [7, 14, 30, 90];
const TYPE_LABELS: Record<string, string> = {
  documents: "📄 From documents",
  general: "🌐 General knowledge",
  unlabelled: "Before answer labels",
};

const fmt = (n: number) => n.toLocaleString();

/** Admin-only usage dashboard. */
export default function Dashboard({ onError }: { onError: (err: unknown) => string }) {
  const [days, setDays] = useState(14);
  const [stats, setStats] = useState<UsageStats | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    let cancelled = false;
    api
      .usageStats(days)
      .then((s) => !cancelled && (setStats(s), setError(null)))
      .catch((e) => !cancelled && setError(onError(e)));
    return () => {
      cancelled = true;
    };
  }, [days, onError]);

  return (
    <div className="dashboard">
      <div className="dash-head">
        <div>
          <h1>Usage</h1>
          <p className="muted small">How VectorFlow is used and how good its answers are. No user identities are shown.</p>
        </div>
        <div className="segmented" role="radiogroup" aria-label="Time range">
          {RANGES.map((d) => (
            <button key={d} type="button" role="radio" aria-checked={days === d} className={days === d ? "active" : ""} onClick={() => setDays(d)}>
              {d} days
            </button>
          ))}
        </div>
      </div>

      {error && <p className="alert error">{error}</p>}
      {!stats ? (
        !error && <p className="muted">Loading…</p>
      ) : (
        <>
          <div className="tiles">
            <Tile label="Questions asked" value={fmt(stats.questions)} sub={`${fmt(stats.conversations)} conversations`} />
            <Tile label="Active users (7 days)" value={fmt(stats.activeUsers7d)} sub={`of ${fmt(stats.users)} accounts`} />
            <Tile
              label="Helpful answers"
              value={stats.satisfaction === null ? "–" : `${Math.round(stats.satisfaction * 100)}%`}
              sub={stats.helpful + stats.notHelpful === 0 ? "no ratings yet" : `👍 ${fmt(stats.helpful)} · 👎 ${fmt(stats.notHelpful)}`}
            />
            <Tile label="Documents" value={fmt(stats.documents)} sub={`${fmt(stats.sharedConversations)} chats shared by link`} />
          </div>

          <section className="card">
            <h2>Questions per day</h2>
            <DailyChart data={stats.questionsPerDay} />
          </section>

          <div className="dash-grid">
            <section className="card">
              <h2>Answer sources</h2>
              <Bars data={stats.answerTypes.map((d) => ({ ...d, label: TYPE_LABELS[d.label] ?? d.label }))} empty="No answers yet" />
            </section>
            <section className="card">
              <h2>Models</h2>
              <Bars data={stats.models} empty="No answers yet" mono />
            </section>
            <section className="card">
              <h2>Most-used documents</h2>
              <Bars data={stats.topDocuments} empty="No document has been used as a source yet" />
            </section>
          </div>

          <section className="card">
            <h2>Recent 👎 feedback</h2>
            {stats.recentNegativeFeedback.length === 0 ? (
              <p className="muted small">No negative feedback. 🎉</p>
            ) : (
              <ul className="feedback-list">
                {stats.recentNegativeFeedback.map((f, i) => (
                  <li key={i}>
                    {f.question && <p className="fb-q">“{f.question}”</p>}
                    {f.note && <p className="fb-note">💬 {f.note}</p>}
                    <p className="muted small fb-a">{f.answer}</p>
                    {f.at && <p className="muted small">{new Date(f.at).toLocaleString()}</p>}
                  </li>
                ))}
              </ul>
            )}
          </section>
        </>
      )}
    </div>
  );
}

function Tile({ label, value, sub }: { label: string; value: string; sub: string }) {
  return (
    <div className="tile">
      <span className="tile-label">{label}</span>
      <span className="tile-value">{value}</span>
      <span className="muted small">{sub}</span>
    </div>
  );
}

/** Single-series column chart with a hover tooltip and a table view. */
function DailyChart({ data }: { data: { date: string; count: number }[] }) {
  const [hover, setHover] = useState<number | null>(null);
  const [table, setTable] = useState(false);
  const max = Math.max(1, ...data.map((d) => d.count));
  const nice = niceMax(max);
  const short = (date: string) => new Date(`${date}T00:00:00`).toLocaleDateString(undefined, { month: "short", day: "numeric" });
  const labelEvery = Math.ceil(data.length / 8);

  return (
    <>
      <button type="button" className="link small table-toggle" onClick={() => setTable((t) => !t)}>
        {table ? "Show chart" : "Show as table"}
      </button>
      {table ? (
        <table className="data-table">
          <thead>
            <tr>
              <th>Date</th>
              <th>Questions</th>
            </tr>
          </thead>
          <tbody>
            {data.map((d) => (
              <tr key={d.date}>
                <td>{short(d.date)}</td>
                <td>{d.count}</td>
              </tr>
            ))}
          </tbody>
        </table>
      ) : (
        <div className="col-chart" role="img" aria-label={`Questions per day: ${data.map((d) => `${short(d.date)} ${d.count}`).join(", ")}`}>
          <div className="col-axis" aria-hidden>
            <span>{nice}</span>
            <span>{nice / 2}</span>
            <span>0</span>
          </div>
          <div className="col-plot" onMouseLeave={() => setHover(null)}>
            <div className="col-grid" aria-hidden>
              <span />
              <span />
              <span />
            </div>
            {data.map((d, i) => (
              <div key={d.date} className={`col ${hover === i ? "hover" : ""}`} onMouseEnter={() => setHover(i)}>
                <div className="col-bar" style={{ height: `${(d.count / nice) * 100}%` }} />
                {hover === i && (
                  <div className={`tooltip ${i > data.length / 2 ? "left" : ""}`}>
                    <strong>{d.count}</strong> question{d.count === 1 ? "" : "s"}
                    <span className="muted">{short(d.date)}</span>
                  </div>
                )}
                <span className="col-label" aria-hidden>
                  {i % labelEvery === 0 || i === data.length - 1 ? short(d.date) : ""}
                </span>
              </div>
            ))}
          </div>
        </div>
      )}
    </>
  );
}

function niceMax(n: number) {
  const step = 10 ** Math.floor(Math.log10(n));
  for (const m of [1, 2, 5, 10]) if (m * step >= n) return m * step === 1 ? 2 : m * step;
  return n;
}

/** Horizontal bars: label + value in text, bar length for comparison. */
function Bars({ data, empty, mono }: { data: LabelCount[]; empty: string; mono?: boolean }) {
  if (data.length === 0) return <p className="muted small">{empty}</p>;
  const max = Math.max(...data.map((d) => d.count));
  const total = data.reduce((s, d) => s + d.count, 0);
  return (
    <ul className="hbars">
      {data.map((d) => (
        <li key={d.label} title={`${d.label}: ${d.count} (${Math.round((100 * d.count) / total)}%)`}>
          <div className="hbar-text">
            <span className={mono ? "mono" : ""}>{d.label}</span>
            <span className="hbar-value">
              {fmt(d.count)} <span className="muted">· {Math.round((100 * d.count) / total)}%</span>
            </span>
          </div>
          <div className="hbar-track">
            <div className="hbar" style={{ width: `${(d.count / max) * 100}%` }} />
          </div>
        </li>
      ))}
    </ul>
  );
}
