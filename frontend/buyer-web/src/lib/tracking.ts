import { request, type BuyerComponents } from "@yuanyuan/api-client";

type S = BuyerComponents["schemas"];
export type PackageTracking = S["PackageTrackingResponse"];
export type DelayNotice = S["DelayNoticeResponse"];
export type DelayLink = S["DelayLinkResponse"];

const BUYER = "/api/buyer/v1";

/** 物流与 FTC 延迟通知（子单号）。 */
export const trackingApi = {
  tracking: (orderNo: string) => request<PackageTracking[]>(`${BUYER}/orders/${encodeURIComponent(orderNo)}/tracking`),
  delayNotices: (orderNo: string) => request<DelayNotice[]>(`${BUYER}/orders/${encodeURIComponent(orderNo)}/delay-notices`),
  respond: (orderNo: string, deliveryNo: string, seq: number, response: "CONSENT" | "CANCEL") =>
    request<DelayNotice>(`${BUYER}/orders/${encodeURIComponent(orderNo)}/delay-notices/respond`, {
      method: "POST",
      body: { deliveryNo, seq, response },
    }),
  /** 邮件签名链接（免登录）：查看只读，回复才生效。 */
  delayLink: (token: string) => request<DelayLink>(`${BUYER}/delay-responses?token=${encodeURIComponent(token)}`),
  respondDelayLink: (token: string, response: "CONSENT" | "CANCEL") =>
    request<DelayLink>(`${BUYER}/delay-responses`, { method: "POST", body: { token, response } }),
};

/** 包裹状态的买家文案在 lib.tracking.status.{码}。 */
