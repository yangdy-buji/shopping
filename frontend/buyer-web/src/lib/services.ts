import { newIdempotencyKey, request, type BuyerComponents } from "@yuanyuan/api-client";
import { DEFAULT_LOCALE } from "@/i18n/config";
import { codeText, type Translator } from "@/i18n/types";

type S = BuyerComponents["schemas"];
export type OfferServiceOption = S["OfferServiceOption"];
export type ServiceOrder = S["ServiceOrderResponse"];
export type ServiceOrderDetail = S["ServiceOrderDetailResponse"];
export type ServiceSlot = S["ServiceSlotResponse"];

const BUYER = "/api/buyer/v1";

type T = Translator<"lib.services">;

/** 上门服务（专题“增值服务”；迭代 6 切片 6A）。 */
export const serviceApi = {
  offerServices: (offerId: string, zip?: string) =>
    request<OfferServiceOption[]>(
      `${BUYER}/offers/${encodeURIComponent(offerId)}/services${zip ? `?zip=${encodeURIComponent(zip)}` : ""}`,
    ),
  detail: (workOrderNo: string) =>
    request<ServiceOrderDetail>(`${BUYER}/service-orders/${encodeURIComponent(workOrderNo)}`),
  slots: (workOrderNo: string) => request<ServiceSlot[]>(`${BUYER}/service-orders/${encodeURIComponent(workOrderNo)}/slots`),
  schedule: (workOrderNo: string, slotId: string) =>
    request<ServiceOrder>(`${BUYER}/service-orders/${encodeURIComponent(workOrderNo)}/schedule`, {
      method: "POST",
      body: { slotId },
      idempotencyKey: newIdempotencyKey(),
    }),
};


export function serviceStatusText(status: string | undefined, t: T): string {
  return codeText(t, "status", status, t("status.DEFAULT"));
}

/** 时段展示：2026-11-08 · 8:00 AM – 12:00 PM（服务地时间）。 */
export function slotText(s: { date?: string; start?: string; end?: string }, t: T, locale: string = DEFAULT_LOCALE): string {
  // 服务地时间（HH:mm，无时区）：美式 12 小时制（Intl 的 en-US 输出在 AM / PM 前用窄不换行空格，与既有文案不同，故手写）
  const time = (v?: string) => {
    if (!v) return "";
    const [h, m] = v.split(":").map(Number);
    const suffix = h >= 12 ? "PM" : "AM";
    const hour = h % 12 === 0 ? 12 : h % 12;
    return `${hour}:${String(m ?? 0).padStart(2, "0")} ${suffix}`;
  };
  // 业务日期（yyyy-MM-dd）按 UTC 解析避免时区偏移；买家看到美式日期（功能验证 #398）
  const d = s.date
    ? new Date(`${s.date}T00:00:00Z`).toLocaleDateString(locale, { weekday: "short", month: "short", day: "numeric", timeZone: "UTC" })
    : "";
  return t("slot", { date: d, start: time(s.start), end: time(s.end) });
}

/** 退货时已完工服务费的规则（购买前公示）。 */
export function completedRefundText(rule: string | undefined, t: T): string {
  if (rule === "ALWAYS") return t("completedRefund.ALWAYS");
  if (rule === "NEVER") return t("completedRefund.NEVER");
  return t("completedRefund.DEFAULT");
}
