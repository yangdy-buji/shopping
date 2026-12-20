import { type AdminComponents, ApiError, request } from "@yuanyuan/api-client";
import { hasPermission } from "../../menu";
import { useStaffSession } from "../../session";
import { t } from "../../i18n";
import { formatSiteTime } from "../../siteTime";

type S = AdminComponents["schemas"];
export type ChatSession = S["ChatDeskSession"];
export type ChatMessage = S["ChatDeskMessage"];
export type ChatOverview = S["ChatDeskOverview"];
export type ChatQueue = S["ChatDeskQueue"];
export type ChatTranscript = S["ChatDeskTranscript"];
export type ChatDetail = S["ChatDeskDetail"];
export type ChatPresence = S["ChatMyPresence"];
export type ChatAgent = S["ChatPresenceItem"];
export type ChatSettings = S["ChatSettingsItem"];
export type ChatBusinessHours = S["ChatBusinessHoursItem"];
export type ChatSummary = S["ChatDeskSummary"];
export type ChatPreview = S["ChatDeskPreview"];
export type ChatAi = S["ChatDeskAi"];
export type OpportunityChat = S["ChatOpportunityChat"];
export type ChatAction = NonNullable<ChatSession["actions"]>[number];
export type ChatStatus = NonNullable<ChatSession["status"]>;
export type PresenceStatus = NonNullable<ChatPresence["status"]>;
export type QueueKey = "waiting" | "mine" | "followup" | "ai" | "message";

const base = "/api/admin/v1/chat";
const opp = (no: string) => `/api/admin/v1/b2b/opportunities/${encodeURIComponent(no)}`;
const one = (id: string) => `${base}/sessions/${encodeURIComponent(id)}`;

export const eventsUrl = (id: string, after: number) => `${one(id)}/events?after=${after}`;

export interface HistoryFilter {
  status?: string;
  needsFollowup?: boolean;
  keyword?: string;
  from?: string;
  to?: string;
  mine?: boolean;
  page: number;
  size: number;
}

/** 坐席台接口（读 chat:agent 或 chat:manage，接待 chat:agent，设置 chat:manage）。 */
export const chatApi = {
  desk: () => request<ChatOverview>(`${base}/desk`),
  history: (f: HistoryFilter) =>
    request<{ items?: ChatSession[]; total?: number }>(
      `${base}/sessions?${new URLSearchParams(
        Object.entries(f)
          .filter(([, v]) => v !== undefined && v !== "" && v !== false)
          .map(([k, v]) => [k, String(v)]),
      )}`,
    ),
  detail: (id: string) => request<ChatDetail>(one(id)),
  transcript: (id: string, after: number) => request<ChatTranscript>(`${one(id)}/transcript?after=${after}`),
  /** 总结的全部版本，新的在前。 */
  summaries: (id: string) => request<{ items?: ChatSummary[] }>(`${one(id)}/summaries`),
  /** 补译最近的买家与 AI 消息（调模型，秒级），返回这些消息的最新样子。 */
  translate: (id: string) => request<{ items?: ChatMessage[] }>(`${one(id)}/translate`, { method: "POST" }),
  preview: (id: string, text: string) => request<ChatPreview>(`${one(id)}/messages/preview`, { method: "POST", body: { text } }),
  /** translation：预览过（可能改过）的译文；不带由系统先译后发。 */
  send: (id: string, clientMessageId: string, text: string, translation?: string) =>
    request<ChatMessage>(`${one(id)}/messages`, { method: "POST", body: { clientMessageId, text, translation } }),
  accept: (id: string, key: string) => request<ChatSession>(`${one(id)}/accept`, { method: "POST", idempotencyKey: key }),
  takeOver: (id: string, key: string) => request<ChatSession>(`${one(id)}/takeover`, { method: "POST", idempotencyKey: key }),
  end: (id: string, key: string) => request<ChatSession>(`${one(id)}/end`, { method: "POST", idempotencyKey: key }),
  transfer: (id: string, agentId: string, key: string) =>
    request<ChatSession>(`${one(id)}/transfer`, { method: "POST", body: { agentId }, idempotencyKey: key }),
  clearFollowup: (id: string, key: string) => request<ChatSession>(`${one(id)}/followup/clear`, { method: "POST", idempotencyKey: key }),
  /** 商机的原始对话（只要商机权限）。 */
  opportunityChats: (no: string) => request<OpportunityChat[]>(`${opp(no)}/chats`),
  opportunityTranscript: (no: string, id: string, after: number) =>
    request<ChatTranscript>(`${opp(no)}/chats/${encodeURIComponent(id)}/transcript?after=${after}`),
  opportunitySummaries: (no: string, id: string) => request<{ items?: ChatSummary[] }>(`${opp(no)}/chats/${encodeURIComponent(id)}/summaries`),
  opportunityTranslate: (no: string, id: string) =>
    request<{ items?: ChatMessage[] }>(`${opp(no)}/chats/${encodeURIComponent(id)}/translate`, { method: "POST" }),
  agents: () => request<ChatAgent[]>(`${base}/agents`),
  heartbeat: () => request<ChatPresence>(`${base}/presence/heartbeat`, { method: "POST" }),
  /** 页面关闭时告知（keepalive：页面卸载后请求照发；sendBeacon 带不了 CSRF 头）。 */
  leave: () => request<void>(`${base}/presence/leave`, { method: "POST", keepalive: true }),
  setPresence: (status: string) => request<ChatPresence>(`${base}/presence`, { method: "PUT", body: { status } }),
  settings: () => request<ChatSettings>(`${base}/settings`),
  saveSettings: (hours: ChatBusinessHours | null, version: number, key: string) =>
    request<ChatSettings>(`${base}/settings`, { method: "PUT", body: { hours, version }, idempotencyKey: key }),
};

/** 当前员工的聊天权限（按钮显隐；接口仍由后端鉴权）。 */
export function useChatPerms() {
  const { data } = useStaffSession();
  const perms = new Set(data?.permissions ?? []);
  return {
    staffId: data?.staffId,
    canServe: hasPermission("chat:agent", perms),
    canManage: hasPermission("chat:manage", perms),
    canOpportunity: hasPermission("b2b:opportunity|b2b:opportunity-lead", perms),
    canConfig: hasPermission("system:config", perms),
  };
}

export const isUnauthenticated = (e: unknown) => e instanceof ApiError && e.isUnauthenticated;
/** 看不到这个会话（没有权限、不存在、参数不对）：重试没有意义。 */
export const isFinal = (e: unknown) => e instanceof ApiError && e.status >= 400 && e.status < 500 && e.status !== 408 && e.status !== 429;
export const isConflict = (e: unknown) => e instanceof ApiError && e.code === "CHAT_CONFLICT";

/** 补译没有成功的说明：限频时说还要等多久。 */
export function translateFailure(e: unknown): string {
  if (e instanceof ApiError && e.status === 429) return t("刚补译过，{{n}} 秒后可以再试", { n: Number(e.details?.retryAfterSeconds ?? 10) });
  return isFinal(e) ? t("补译不可用") : t("补译没有成功，可以再试");
}

export const DESK_KEY = ["chat-desk"] as const;
export const PRESENCE_KEY = ["chat-presence"] as const;
export const DESK_POLL_MS = 5_000;
/** 标签页在后台时的轮询间隔。 */
export const HIDDEN_POLL_MS = 15_000;
export const pollEvery = (ms: number) => (document.visibilityState === "hidden" ? Math.max(ms, HIDDEN_POLL_MS) : ms);

/** 需要坐席马上看的数量：排队的 + 我接待的会话里买家的话还没回的。 */
export function unreadCount(desk?: ChatOverview): number {
  if (!desk) return 0;
  return (desk.waiting?.total ?? 0) + (desk.mine?.items ?? []).filter((s) => s.unansweredSince).length;
}

// ---------------------------------------------------------------- 字典（dict.ts 的约定）

export const STATUS: Record<string, string> = {
  NEW: t("新会话"),
  WAITING_HUMAN: t("等待接起"),
  HUMAN_ACTIVE: t("人工接待中"),
  AI_ACTIVE: t("AI 接待中"),
  MESSAGE_ONLY: t("只收留言"),
  CLOSED: t("已结束"),
};
export const STATUS_COLOR: Record<string, string> = {
  NEW: "default",
  WAITING_HUMAN: "red",
  HUMAN_ACTIVE: "green",
  AI_ACTIVE: "blue",
  MESSAGE_ONLY: "orange",
  CLOSED: "default",
};
export const PRESENCE: Record<string, string> = { ONLINE: t("在线"), AWAY: t("暂离"), OFFLINE: t("离线") };
export const FOLLOWUP: Record<string, string> = {
  MESSAGE_LEFT: t("买家留言"),
  UNANSWERED: t("结束时没回完"),
  CONTACT_SUBMITTED: t("已提交联系方式"),
};
export const LANGUAGE: Record<string, string> = { en: t("英文"), zh: t("中文") };
export const SENDER: Record<string, string> = { BUYER: t("买家"), AI: t("AI 助手"), AGENT: t("坐席"), SYSTEM: t("系统") };
export const EVENT_TYPE: Record<string, string> = {
  STATUS: t("状态变更"),
  TRANSFER: t("转交"),
  FOLLOWUP: t("待跟进"),
  CONTACT: t("联系方式"),
  ANONYMIZED: t("已匿名化"),
  AI: t("AI 一轮没有正常回答"),
  AI_REVIEW: t("AI 回答复核"),
};
export const EVENT_REASON: Record<string, string> = {
  BUYER_MESSAGE: t("买家发消息"),
  WAIT_TIMEOUT: t("等待超时"),
  AGENT_ACCEPT: t("坐席接起"),
  AGENT_TAKEOVER: t("坐席接管"),
  AGENT_ABSENT: t("坐席离线未回"),
  AGENT_END: t("坐席结束"),
  BUYER_CLOSE: t("买家关闭"),
  IDLE_TIMEOUT: t("长时间没有往来"),
  AI_FAILED: t("AI 不可用"),
  BUYER_REQUEST: t("买家要求人工"),
  UNRESOLVED: t("没解决"),
  COMMERCIAL_TERMS: t("问到商务条款"),
  AI_NEEDS_HUMAN: t("AI 转人工"),
  KEYWORD: t("命中关键词"),
  MESSAGE_LEFT: t("买家留言"),
  UNANSWERED: t("结束时没回完"),
  CONTACT_SUBMITTED: t("已提交联系方式"),
  CLEARED: t("已清除"),
  TIMEOUT: t("AI 超时"),
  UNAVAILABLE: t("AI 服务出错"),
  BUDGET: t("AI 预算用完"),
  DISABLED: t("AI 开关关着"),
  SESSION_LIMIT: t("本会话的 AI 轮数到上限"),
  VISITOR_LIMIT: t("访客当日的 AI 轮数到上限"),
  IP_LIMIT: t("同一来源 IP 当日的 AI 轮数到上限"),
  OFF: t("AI 停用"),
  STUCK: t("AI 一直没有回答"),
  ERROR: t("AI 处理出错"),
  BLOCKED: t("回答没过检查，已换固定文案"),
  FLAGGED: t("复核拦下一稿"),
  NO_VERDICT: t("复核没拿到判定，按没过处理"),
  REFUSED: t("模型拒答，已换固定文案"),
  PII: t("内容里有个人信息，没有调用 AI"),
  INVALID_OUTPUT: t("AI 输出不合格，已换固定文案"),
  OUT: t("转出"),
  IN: t("转入"),
};
/** AI 现在不能接待这个会话的原因。 */
export const AI_OFF: Record<string, string> = {
  DISABLED: t("开关关着"),
  BUDGET: t("本月预算用完"),
  DEGRADED: t("连续失败，暂停中"),
  SESSION_LIMIT: t("本会话轮数到上限"),
  VISITOR_LIMIT: t("访客或来源 IP 当日轮数到上限"),
};
export const DAYS: Record<string, string> = {
  MON: t("周一"),
  TUE: t("周二"),
  WED: t("周三"),
  THU: t("周四"),
  FRI: t("周五"),
  SAT: t("周六"),
  SUN: t("周日"),
};

export const time = (v?: string | null) => (v ? formatSiteTime(v) : "—");
