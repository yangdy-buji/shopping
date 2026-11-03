import { request, type BuyerComponents } from "@yuanyuan/api-client";

type S = BuyerComponents["schemas"];
export type PrivacyRequestResponse = S["PrivacyRequestResponse"];
export type PrivacyRequestItem = S["PrivacyRequestItem"];
export type PrivacyRequestType = "ACCESS" | "DELETE" | "CORRECT" | "EXPORT" | "OPT_OUT_SALE";

const BASE = "/api/buyer/v1/privacy";

/** 隐私权利请求（游客只能 OPT_OUT_SALE；其余须登录）。requestId 为幂等键。 */
export const privacyApi = {
  submit: (body: { requestId: string; type: PrivacyRequestType; visitorId?: string; jurisdiction?: string }) =>
    request<PrivacyRequestResponse>(`${BASE}/requests`, { method: "POST", body }),
  mine: () => request<PrivacyRequestItem[]>(`${BASE}/requests`),
};

/** 访问 / 导出请求完成后 30 天内的数据下载地址（JSON 附件，浏览器带会话 Cookie 直接下载）。 */
export function exportUrl(requestNo: string): string {
  return `${BASE}/requests/${encodeURIComponent(requestNo)}/export`;
}

export const REQUEST_TYPE_TEXT: Record<PrivacyRequestType, string> = {
  ACCESS: "Know what personal information you have about me",
  EXPORT: "Get a copy of my personal information",
  CORRECT: "Correct my personal information",
  DELETE: "Delete my personal information",
  OPT_OUT_SALE: "Opt out of sale and sharing",
};

export const REQUEST_STATUS_TEXT: Record<string, string> = {
  RECEIVED: "Received",
  IN_PROGRESS: "In progress",
  COMPLETED: "Completed",
  REJECTED: "Closed",
};

export function newRequestId(): string {
  return typeof crypto !== "undefined" && typeof crypto.randomUUID === "function"
    ? crypto.randomUUID()
    : `${Date.now()}-${Math.random().toString(36).slice(2)}`;
}

export const US_STATES = [
  "AL", "AK", "AZ", "AR", "CA", "CO", "CT", "DE", "DC", "FL", "GA", "HI", "ID", "IL", "IN", "IA", "KS", "KY", "LA", "ME",
  "MD", "MA", "MI", "MN", "MS", "MO", "MT", "NE", "NV", "NH", "NJ", "NM", "NY", "NC", "ND", "OH", "OK", "OR", "PA", "PR",
  "RI", "SC", "SD", "TN", "TX", "UT", "VT", "VA", "WA", "WV", "WI", "WY",
] as const;
