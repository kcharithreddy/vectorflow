import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import App from "./App";
import SharedView from "./components/SharedView";
import "./styles.css";

// /share/<token> is a public, read-only view of a shared conversation (no login).
const SHARE = /^\/share\/([A-Za-z0-9_-]{43})\/?$/.exec(window.location.pathname);

createRoot(document.getElementById("root")!).render(
  <StrictMode>
    {SHARE ? <SharedView token={SHARE[1]} /> : <App />}
  </StrictMode>,
);
