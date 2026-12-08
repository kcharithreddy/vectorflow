// Minimal GraphQL client for the VectorFlow gateway.

export type Role = "VIEWER" | "EDITOR" | "ADMIN";

export interface User {
  id: string;
  email: string;
  role: Role;
  createdAt: string;
}

export interface Metadata {
  category: string | null;
  tags: string[] | null;
}

export interface DocumentItem {
  id: string;
  title: string;
  chunkCount: number;
  status: "PROCESSING" | "COMPLETED" | "FAILED";
  /** Why processing failed (FAILED only). */
  statusMessage?: string | null;
  ownerEmail: string | null;
  createdAt: string;
  metadata: Metadata | null;
}

export interface DocumentPage {
  items: DocumentItem[];
  totalCount: number;
  hasNext: boolean;
}

export interface Source {
  documentId: string;
  title: string;
  snippet: string;
  relevance: number;
}

/** Where an answer came from: the user's documents or the model's general knowledge. */
export type AnswerType = "documents" | "general";

/** How to answer: documents when relevant (auto), strictly documents, or general knowledge. */
export type AnswerMode = "auto" | "documents" | "general";

export interface AskResult {
  answer: string;
  confidence: number;
  sources: Source[];
  answerType?: AnswerType | null;
  model?: string | null;
}

export interface DocumentContent {
  documentId: string;
  title: string;
  metadata: Metadata | null;
  chunks: { index: number; text: string }[];
}

/** The stream sends sources in the AI service's snake_case; the UI uses camelCase. */
export function toSource(s: Record<string, unknown>): Source {
  return {
    documentId: String(s.documentId ?? s.document_id ?? ""),
    title: String(s.title ?? "Untitled"),
    snippet: String(s.snippet ?? ""),
    relevance: Number(s.relevance ?? 0),
  };
}

export interface ChatOptions {
  models: string[];
  default_model: string;
  modes: AnswerMode[];
  hybrid_search: boolean;
}

export interface SearchHit {
  id: string;
  documentId: string;
  title: string;
  snippet: string;
  score: number;
  metadata: Metadata | null;
}

export interface UploadResult {
  documentId: string;
  title: string;
  chunkCount: number;
  status: string;
  message: string;
  fileType: string;
  pages: number | null;
  characters: number;
}

export interface Conversation {
  id: string;
  title: string;
  createdAt: string;
  updatedAt: string;
  shareToken?: string | null;
  sharedAt?: string | null;
}

export interface LabelCount {
  label: string;
  count: number;
}

export interface UsageStats {
  days: number;
  users: number;
  activeUsers7d: number;
  documents: number;
  conversations: number;
  questions: number;
  answers: number;
  sharedConversations: number;
  helpful: number;
  notHelpful: number;
  satisfaction: number | null;
  questionsPerDay: { date: string; count: number }[];
  answerTypes: LabelCount[];
  models: LabelCount[];
  topDocuments: LabelCount[];
  recentNegativeFeedback: { question: string | null; answer: string; note: string | null; at: string | null }[];
}

/** An account as the admin Users page sees it. */
export interface UserAccount {
  id: string;
  email: string;
  role: Role;
  createdAt: string | null;
  lastLoginAt: string | null;
  documentCount: number;
  conversationCount: number;
}

export interface AccountWithPassword {
  user: UserAccount;
  /** Shown once; null when the admin chose the password. */
  temporaryPassword: string | null;
}

export interface PublicConfig {
  demoAccounts: boolean;
  registration: boolean;
}

export interface SharedConversation {
  title: string;
  sharedAt: string;
  messages: {
    role: "user" | "assistant";
    content: string;
    sources: Record<string, unknown>[];
    answerType: AnswerType | null;
    model: string | null;
    createdAt: string;
  }[];
}

/** Public URL of a shared conversation. */
export const shareUrl = (token: string) => `${window.location.origin}/share/${token}`;

export interface ChatMessageItem {
  id: string;
  role: "user" | "assistant";
  content: string;
  sources: Source[];
  confidence: number | null;
  answerType: AnswerType | null;
  model: string | null;
  feedback: number | null;
  feedbackNote: string | null;
  createdAt: string;
}

export interface ConversationEvent {
  id: string;
  title: string;
  created: boolean;
  /** Id the streamed answer will be saved under (used to rate it). */
  messageId?: string;
}

export interface Filters {
  category?: string;
  tags?: string[];
  documentIds?: string[];
}

export class ApiError extends Error {
  constructor(message: string, readonly classification?: string) {
    super(message);
  }
  get isAuthError() {
    return this.classification === "UNAUTHORIZED";
  }
}

const TOKEN_KEY = "vectorflow.token";

export function getToken(): string | null {
  try {
    return localStorage.getItem(TOKEN_KEY);
  } catch {
    return null;
  }
}

export function setToken(token: string | null) {
  try {
    if (token) localStorage.setItem(TOKEN_KEY, token);
    else localStorage.removeItem(TOKEN_KEY);
  } catch {
    /* storage unavailable - token lives for this page only */
  }
}

async function gql<T>(query: string, variables: Record<string, unknown> = {}): Promise<T> {
  const token = getToken();
  let res: Response;
  try {
    res = await fetch("/graphql", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        ...(token ? { Authorization: `Bearer ${token}` } : {}),
      },
      body: JSON.stringify({ query, variables }),
    });
  } catch {
    throw new ApiError("Cannot reach the VectorFlow gateway. Is it running?");
  }
  let body: { data?: T; errors?: { message: string; extensions?: { classification?: string } }[] };
  try {
    body = await res.json();
  } catch {
    throw new ApiError(`Gateway returned HTTP ${res.status}. It may still be starting.`);
  }
  if (body.errors?.length) {
    const e = body.errors[0];
    throw new ApiError(e.message, e.extensions?.classification);
  }
  return body.data as T;
}

function cleanFilters(f?: Filters): Filters | null {
  if (!f) return null;
  const out: Filters = {};
  if (f.category?.trim()) out.category = f.category.trim();
  if (f.tags?.length) out.tags = f.tags;
  if (f.documentIds?.length) out.documentIds = f.documentIds;
  return Object.keys(out).length ? out : null;
}

const USER_FIELDS = "id email role createdAt";
const ACCOUNT_FIELDS = "id email role createdAt lastLoginAt documentCount conversationCount";

export const api = {
  async login(email: string, password: string) {
    const d = await gql<{ login: { token: string; user: User } }>(
      `mutation($e:String!,$p:String!){ login(input:{email:$e,password:$p}){ token user{ ${USER_FIELDS} } } }`,
      { e: email, p: password },
    );
    return d.login;
  },

  async register(email: string, password: string) {
    const d = await gql<{ register: { token: string; user: User } }>(
      `mutation($e:String!,$p:String!){ register(input:{email:$e,password:$p}){ token user{ ${USER_FIELDS} } } }`,
      { e: email, p: password },
    );
    return d.register;
  },

  async me() {
    const d = await gql<{ me: User | null }>(`{ me { ${USER_FIELDS} } }`);
    return d.me;
  },

  async documents(page = 1, pageSize = 50, mine = false) {
    const d = await gql<{ documents: DocumentPage }>(
      `query($p:Int,$s:Int,$m:Boolean){ documents(page:$p,pageSize:$s,mine:$m){
         totalCount hasNext items{ id title chunkCount status statusMessage ownerEmail createdAt metadata{ category tags } } } }`,
      { p: page, s: pageSize, m: mine },
    );
    return d.documents;
  },

  async ingest(title: string, content: string, category?: string, tags?: string[]) {
    const metadata = category || tags?.length ? { category: category || null, tags: tags ?? [] } : null;
    const d = await gql<{ ingest: { documentId: string; chunkCount: number; status: string; message: string } }>(
      `mutation($t:String!,$c:String!,$m:MetadataInput){ ingest(input:{title:$t,content:$c,metadata:$m}){
         documentId chunkCount status message } }`,
      { t: title, c: content, m: metadata },
    );
    return d.ingest;
  },

  /**
   * Upload a PDF/DOCX/text file. The server reads it right away (bad files fail here) and
   * returns status PROCESSING; embedding runs in the background and the Documents list
   * shows when it's ready.
   */
  async uploadFile(file: File, opts: { title?: string; category?: string; tags?: string[] } = {}) {
    const form = new FormData();
    form.append("file", file);
    if (opts.title?.trim()) form.append("title", opts.title.trim());
    if (opts.category?.trim()) form.append("category", opts.category.trim());
    if (opts.tags?.length) form.append("tags", opts.tags.join(","));

    const token = getToken();
    let res: Response;
    try {
      res = await fetch("/api/documents/upload", {
        method: "POST",
        headers: token ? { Authorization: `Bearer ${token}` } : {},
        body: form,
      });
    } catch {
      throw new ApiError("Cannot reach the VectorFlow gateway. Is it running?");
    }
    let body: UploadResult & { error?: string };
    try {
      body = await res.json();
    } catch {
      throw new ApiError(res.status === 413 ? "File is too large (max 20 MB)" : `Upload failed (HTTP ${res.status})`);
    }
    if (!res.ok) {
      throw new ApiError(body.error ?? `Upload failed (HTTP ${res.status})`, res.status === 401 ? "UNAUTHORIZED" : undefined);
    }
    return body as UploadResult;
  },

  async deleteDocument(id: string) {
    const d = await gql<{ deleteDocument: { success: boolean; message: string } }>(
      `mutation($id:ID!){ deleteDocument(documentId:$id){ success message } }`,
      { id },
    );
    return d.deleteDocument;
  },

  async ask(question: string, maxSources = 5, filters?: Filters) {
    const d = await gql<{ ask: AskResult }>(
      `query($q:String!,$n:Int,$f:FilterInput){ ask(question:$q,maxSources:$n,filters:$f){
         answer confidence sources{ documentId title snippet relevance } } }`,
      { q: question, n: maxSources, f: cleanFilters(filters) },
    );
    return d.ask;
  },

  /**
   * Streaming ask: calls onDelta with answer text as it is generated, then
   * resolves with the final result (confidence + sources to show).
   */
  async askStream(
    question: string,
    onDelta: (text: string) => void,
    opts: {
      maxSources?: number;
      filters?: Filters;
      signal?: AbortSignal;
      conversationId?: string | null;
      regenerate?: boolean;
      mode?: AnswerMode;
      model?: string | null;
      /** Only answer from these documents. */
      documentIds?: string[];
      /** Replace the conversation's last question (and its answer) with this one. */
      editLast?: boolean;
      onConversation?: (c: ConversationEvent) => void;
    } = {},
  ): Promise<AskResult> {
    const token = getToken();
    const f = cleanFilters(opts.filters);
    let res: Response;
    try {
      res = await fetch("/api/ask/stream", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          Accept: "text/event-stream, application/json", // JSON for errors (401/400)
          ...(token ? { Authorization: `Bearer ${token}` } : {}),
        },
        body: JSON.stringify({
          question,
          maxSources: opts.maxSources ?? 5,
          category: f?.category,
          tags: f?.tags,
          conversationId: opts.conversationId ?? null,
          regenerate: opts.regenerate ?? false,
          mode: opts.mode ?? "auto",
          model: opts.model || null,
          documentIds: opts.documentIds?.length ? opts.documentIds : (f?.documentIds ?? null),
          editLast: opts.editLast ?? false,
        }),
        signal: opts.signal,
      });
    } catch (err) {
      if (err instanceof DOMException && err.name === "AbortError") throw err;
      throw new ApiError("Cannot reach the VectorFlow gateway. Is it running?");
    }
    if (!res.ok || !res.body) {
      let message = `Request failed (HTTP ${res.status})`;
      try {
        message = (await res.json()).error ?? message;
      } catch {
        /* not JSON */
      }
      throw new ApiError(message, res.status === 401 ? "UNAUTHORIZED" : undefined);
    }

    const reader = res.body.getReader();
    const decoder = new TextDecoder();
    let buffer = "";
    let answer = "";
    let result: AskResult | null = null;

    const handle = (block: string) => {
      let event = "message";
      const data: string[] = [];
      for (const line of block.split("\n")) {
        if (line.startsWith("event:")) event = line.slice(6).trim();
        else if (line.startsWith("data:")) data.push(line.slice(5).replace(/^ /, ""));
      }
      if (!data.length) return;
      const payload = JSON.parse(data.join("\n"));
      if (event === "conversation") {
        opts.onConversation?.(payload as ConversationEvent);
      } else if (event === "delta") {
        answer += payload.text;
        onDelta(payload.text);
      } else if (event === "done") {
        result = {
          answer: answer.trim(),
          confidence: payload.confidence,
          sources: (payload.sources ?? []).map(toSource),
          answerType: payload.answer_type ?? null,
          model: payload.model ?? null,
        };
      } else if (event === "error") {
        throw new ApiError(payload.message);
      }
    };

    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      buffer += decoder.decode(value, { stream: true }).replace(/\r\n/g, "\n");
      let sep: number;
      while ((sep = buffer.indexOf("\n\n")) !== -1) {
        handle(buffer.slice(0, sep));
        buffer = buffer.slice(sep + 2);
      }
    }
    if (buffer.trim()) handle(buffer);
    if (!result) throw new ApiError("The answer stream ended unexpectedly.");
    return result;
  },

  async shareConversation(id: string) {
    const d = await gql<{ shareConversation: Conversation }>(
      `mutation($id:ID!){ shareConversation(id:$id){ id title createdAt updatedAt shareToken sharedAt } }`,
      { id },
    );
    return d.shareConversation;
  },

  async unshareConversation(id: string) {
    const d = await gql<{ unshareConversation: Conversation }>(
      `mutation($id:ID!){ unshareConversation(id:$id){ id title createdAt updatedAt shareToken sharedAt } }`,
      { id },
    );
    return d.unshareConversation;
  },

  /** A shared conversation; works without signing in. */
  /** Sign-in page settings; null if the server is unreachable or too old to say. */
  async publicConfig(): Promise<PublicConfig | null> {
    try {
      const res = await fetch("/api/public/config", { headers: { Accept: "application/json" } });
      return res.ok ? ((await res.json()) as PublicConfig) : null;
    } catch {
      return null;
    }
  },

  async shared(token: string): Promise<SharedConversation> {
    let res: Response;
    try {
      res = await fetch(`/api/shared/${encodeURIComponent(token)}`, { headers: { Accept: "application/json" } });
    } catch {
      throw new ApiError("Cannot reach VectorFlow. Please try again later.");
    }
    if (!res.ok) {
      let message = `Could not load this conversation (HTTP ${res.status})`;
      try {
        message = (await res.json()).error ?? message;
      } catch {
        /* not JSON */
      }
      throw new ApiError(message);
    }
    return res.json();
  },

  /** Admin usage dashboard. */
  async usageStats(days: number) {
    const d = await gql<{ usageStats: UsageStats }>(
      `query($d:Int){ usageStats(days:$d){ days users activeUsers7d documents conversations questions answers sharedConversations
         helpful notHelpful satisfaction questionsPerDay{ date count } answerTypes{ label count } models{ label count }
         topDocuments{ label count } recentNegativeFeedback{ question answer note at } } }`,
      { d: days },
    );
    return d.usageStats;
  },

  /** Full text of a document, for previewing a cited source. */
  async documentContent(id: string) {
    const d = await gql<{ documentContent: DocumentContent | null }>(
      `query($id:ID!){ documentContent(id:$id){ documentId title metadata{ category tags } chunks{ index text } } }`,
      { id },
    );
    return d.documentContent;
  },

  /** Rate an answer: 1 helpful, -1 not helpful, 0 clear. */
  async rateMessage(id: string, rating: 1 | -1 | 0, note?: string) {
    const d = await gql<{ rateMessage: { id: string; feedback: number | null } }>(
      `mutation($id:ID!,$r:Int!,$n:String){ rateMessage(id:$id, rating:$r, note:$n){ id feedback } }`,
      { id, r: rating, n: note ?? null },
    );
    return d.rateMessage;
  },

  /** Models and answer modes the server allows. */
  async chatOptions(): Promise<ChatOptions> {
    const token = getToken();
    let res: Response;
    try {
      res = await fetch("/api/chat/options", {
        headers: { Accept: "application/json", ...(token ? { Authorization: `Bearer ${token}` } : {}) },
      });
    } catch {
      throw new ApiError("Cannot reach the VectorFlow gateway. Is it running?");
    }
    if (!res.ok) throw new ApiError(`Could not load chat options (HTTP ${res.status})`, res.status === 401 ? "UNAUTHORIZED" : undefined);
    return res.json();
  },

  async conversations(limit = 50) {
    const d = await gql<{ conversations: Conversation[] }>(
      `query($l:Int){ conversations(limit:$l){ id title createdAt updatedAt shareToken sharedAt } }`,
      { l: limit },
    );
    return d.conversations;
  },

  async conversationMessages(id: string) {
    const d = await gql<{ conversation: (Conversation & { messages: ChatMessageItem[] }) | null }>(
      `query($id:ID!){ conversation(id:$id){ id title createdAt updatedAt
         messages{ id role content confidence answerType model feedback feedbackNote createdAt sources{ documentId title snippet relevance } } } }`,
      { id },
    );
    return d.conversation;
  },

  async renameConversation(id: string, title: string) {
    await gql(`mutation($id:ID!,$t:String!){ renameConversation(id:$id,title:$t){ id } }`, { id, t: title });
  },

  async deleteConversation(id: string) {
    await gql(`mutation($id:ID!){ deleteConversation(id:$id){ success } }`, { id });
  },

  /** Admin: every account with activity counts. */
  async users() {
    const d = await gql<{ users: UserAccount[] }>(`{ users { ${ACCOUNT_FIELDS} } }`);
    return d.users;
  },

  /** Admin: create an account. Without a password a temporary one is generated and returned once. */
  async createUser(email: string, role: Role, password?: string) {
    const d = await gql<{ createUser: AccountWithPassword }>(
      `mutation($i:CreateUserInput!){ createUser(input:$i){ temporaryPassword user{ ${ACCOUNT_FIELDS} } } }`,
      { i: { email, role, password: password || null } },
    );
    return d.createUser;
  },

  async resetUserPassword(userId: string) {
    const d = await gql<{ resetUserPassword: AccountWithPassword }>(
      `mutation($id:ID!){ resetUserPassword(userId:$id){ temporaryPassword user{ ${ACCOUNT_FIELDS} } } }`,
      { id: userId },
    );
    return d.resetUserPassword;
  },

  async deleteUser(userId: string) {
    await gql(`mutation($id:ID!){ deleteUser(userId:$id){ success } }`, { id: userId });
  },

  async assignRole(userId: string, role: Role) {
    const d = await gql<{ assignRole: { user: User } }>(
      `mutation($i:AssignRoleInput!){ assignRole(input:$i){ user{ ${USER_FIELDS} } } }`,
      { i: { userId, role } },
    );
    return d.assignRole.user;
  },

  /** Change your own password. Other sessions are signed out; the returned token keeps this one going. */
  async changePassword(currentPassword: string, newPassword: string) {
    const d = await gql<{ changePassword: { token: string; user: User } }>(
      `mutation($c:String!,$n:String!){ changePassword(currentPassword:$c,newPassword:$n){ token user{ ${USER_FIELDS} } } }`,
      { c: currentPassword, n: newPassword },
    );
    return d.changePassword;
  },

  async search(query: string, limit = 8, filters?: Filters) {
    const d = await gql<{ search: { results: SearchHit[] } }>(
      `query($q:String!,$l:Int,$f:FilterInput){ search(query:$q,limit:$l,filters:$f){
         results{ id documentId title snippet score metadata{ category tags } } } }`,
      { q: query, l: limit, f: cleanFilters(filters) },
    );
    return d.search.results;
  },
};
