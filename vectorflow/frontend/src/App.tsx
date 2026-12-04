import { useCallback, useEffect, useState } from "react";
import { ApiError, api, getToken, setToken, type User } from "./api";
import AuthScreen from "./components/AuthScreen";
import ChatList from "./components/ChatList";
import ChatPanel from "./components/ChatPanel";
import Dashboard from "./components/Dashboard";
import DocumentsPanel from "./components/DocumentsPanel";
import Icon, { Logo } from "./components/Icons";

export default function App() {
  const [user, setUser] = useState<User | null>(null);
  const [checking, setChecking] = useState(() => !!getToken());
  const [docsVersion, setDocsVersion] = useState(0);
  const [sidebarOpen, setSidebarOpen] = useState(false);
  const [sideTab, setSideTab] = useState<"chats" | "docs">("chats");
  const [conversationId, setConversationId] = useState<string | null>(null);
  const [chatsVersion, setChatsVersion] = useState(0);
  const [view, setView] = useState<"chat" | "usage">("chat");

  // Restore the session from a saved token.
  useEffect(() => {
    if (!getToken()) return;
    api
      .me()
      .then((me) => {
        if (me) setUser(me);
        else setToken(null);
      })
      .catch(() => setToken(null))
      .finally(() => setChecking(false));
  }, []);

  const logout = useCallback(() => {
    setToken(null);
    setUser(null);
    setConversationId(null);
    setView("chat");
  }, []);

  const selectConversation = useCallback((id: string | null) => {
    setConversationId(id);
    setSidebarOpen(false);
    setView("chat");
  }, []);

  // A message we sent started (or continued) a conversation: select it and refresh the list order.
  const onConversation = useCallback((c: { id: string }) => {
    setConversationId(c.id);
    setChatsVersion((v) => v + 1);
  }, []);

  // Any call that fails with UNAUTHORIZED means the token expired: sign out.
  const handleError = useCallback(
    (err: unknown): string => {
      if (err instanceof ApiError && err.isAuthError) {
        logout();
        return "Your session expired. Please sign in again.";
      }
      return err instanceof Error ? err.message : "Something went wrong";
    },
    [logout],
  );

  if (checking) {
    return (
      <div className="center-screen">
        <Logo size={40} />
      </div>
    );
  }

  if (!user) {
    return (
      <AuthScreen
        onAuthenticated={(token, u) => {
          setToken(token);
          setUser(u);
        }}
      />
    );
  }

  const canEdit = user.role === "EDITOR" || user.role === "ADMIN";

  const name = user.email.split("@")[0];
  const newChat = () => selectConversation(null);

  return (
    <div className={`app ${sidebarOpen ? "drawer-open" : ""}`}>
      <aside className={`sidebar ${sidebarOpen ? "open" : ""}`}>
        <div className="side-head">
          <div className="brand">
            <Logo />
            <span className="brand-name">VectorFlow</span>
          </div>
          <button className="icon-btn only-mobile" aria-label="Close sidebar" onClick={() => setSidebarOpen(false)}>
            <Icon name="close" />
          </button>
        </div>
        <button className="new-chat" onClick={newChat}>
          <Icon name="plus" size={16} /> New chat
        </button>
        <div className="tabs side-tabs" role="tablist">
          <button role="tab" aria-selected={sideTab === "chats"} className={sideTab === "chats" ? "active" : ""} onClick={() => setSideTab("chats")}>
            <Icon name="chat" size={15} /> Chats
          </button>
          <button role="tab" aria-selected={sideTab === "docs"} className={sideTab === "docs" ? "active" : ""} onClick={() => setSideTab("docs")}>
            <Icon name="doc" size={15} /> Documents
          </button>
        </div>
        <div className="side-scroll">
          {sideTab === "chats" ? (
            <ChatList activeId={conversationId} version={chatsVersion} onSelect={selectConversation} onError={handleError} />
          ) : (
            <DocumentsPanel
              user={user}
              canEdit={canEdit}
              version={docsVersion}
              onChanged={() => setDocsVersion((v) => v + 1)}
              onError={handleError}
            />
          )}
        </div>
        <div className="side-foot">
          <span className="avatar" aria-hidden>
            {name.charAt(0).toUpperCase()}
          </span>
          <div className="who">
            <span className="user-email" title={user.email}>
              {user.email}
            </span>
            <span className={`role role-${user.role.toLowerCase()}`}>{user.role.toLowerCase()}</span>
          </div>
          <button className="icon-btn" onClick={logout} title="Sign out">
            <Icon name="logout" />
            <span className="sr-only">Sign out</span>
          </button>
        </div>
      </aside>
      <div className="scrim" onClick={() => setSidebarOpen(false)} aria-hidden />

      <main className="main">
        <header className="topbar">
          <button className="icon-btn only-mobile" aria-label="Toggle sidebar" onClick={() => setSidebarOpen((o) => !o)}>
            <Icon name="menu" />
          </button>
          <div className="topbar-title">{view === "usage" ? "Usage" : "VectorFlow"}</div>
          <div className="topbar-right">
            {user.role === "ADMIN" && (
              <button
                className={`btn ghost small ${view === "usage" ? "active" : ""}`}
                aria-pressed={view === "usage"}
                aria-label={view === "usage" ? "Back to chat" : "Usage dashboard"}
                onClick={() => setView((v) => (v === "usage" ? "chat" : "usage"))}
              >
                <Icon name={view === "usage" ? "back" : "chart"} size={16} />
                <span className="hide-narrow">{view === "usage" ? "Back to chat" : "Usage"}</span>
              </button>
            )}
            <button className="icon-btn only-mobile" aria-label="New chat" onClick={newChat}>
              <Icon name="edit" />
            </button>
          </div>
        </header>
        {view === "usage" && user.role === "ADMIN" ? (
          <Dashboard onError={handleError} />
        ) : (
          <ChatPanel
            canEdit={canEdit}
            userName={name}
            conversationId={conversationId}
            onConversation={onConversation}
            onError={handleError}
          />
        )}
      </main>
    </div>
  );
}
