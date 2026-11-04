import { request, type BuyerComponents } from "@yuanyuan/api-client";

type S = BuyerComponents["schemas"];
export type NotificationPreferenceItem = S["NotificationPreferenceItem"];
export type NotificationPreferenceList = S["NotificationPreferenceList"];
export type UnsubscribeStatus = S["UnsubscribeStatus"];

const PREFS = "/api/buyer/v1/account/notification-preferences";
const UNSUBSCRIBE = "/api/buyer/v1/notifications/unsubscribe";

/** 通知偏好中心与邮件退订（买家端 #19；迭代 6 切片 6B，变更 iteration-5 #156）。 */
export const notificationPreferenceApi = {
  list: () => request<NotificationPreferenceList>(PREFS),
  update: (key: string, optedIn: boolean) =>
    request<NotificationPreferenceList>(`${PREFS}/${encodeURIComponent(key)}`, { method: "PUT", body: { optedIn } }),
  describeUnsubscribe: (token: string) => request<UnsubscribeStatus>(`${UNSUBSCRIBE}?token=${encodeURIComponent(token)}`),
  unsubscribe: (token: string) =>
    request<UnsubscribeStatus>(`${UNSUBSCRIBE}?token=${encodeURIComponent(token)}`, { method: "POST" }),
};
