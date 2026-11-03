import { request, type BuyerComponents } from "@yuanyuan/api-client";

type S = BuyerComponents["schemas"];
export type InboxItem = S["InboxItem"];
export type InboxPage = S["InboxPage"];

const BASE = "/api/buyer/v1/inbox";

/** 站内信（消息中心，买家端 #23；一期收尾 A3，设计变更 iteration-4 #313）。 */
export const inboxApi = {
  list: (page = 1, unreadOnly = false) => request<InboxPage>(`${BASE}?page=${page}&size=20&unreadOnly=${unreadOnly}`),
  unreadCount: () => request<S["UnreadCount"]>(`${BASE}/unread-count`),
  markRead: (ids: string[]) => request<S["MarkReadResponse"]>(`${BASE}/read`, { method: "POST", body: { ids } }),
  markAllRead: () => request<S["MarkReadResponse"]>(`${BASE}/read-all`, { method: "POST" }),
};

/** 只跳站内相对路径（与后端写入时的白名单一致，防开放跳转）。 */
export function safeLink(link: string | undefined): string | undefined {
  if (!link || !link.startsWith("/") || link.startsWith("//") || link.includes("\\")) return undefined;
  return link;
}

/** 角标显示：0 不显示，超过 99 显示 99+。 */
export function badgeText(unread: number): string | undefined {
  if (!unread || unread <= 0) return undefined;
  return unread > 99 ? "99+" : String(unread);
}
