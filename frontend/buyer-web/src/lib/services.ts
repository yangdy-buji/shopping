import { newIdempotencyKey, request, type BuyerComponents } from "@yuanyuan/api-client";

type S = BuyerComponents["schemas"];
export type OfferServiceOption = S["OfferServiceOption"];
export type ServiceOrder = S["ServiceOrderResponse"];
export type ServiceOrderDetail = S["ServiceOrderDetailResponse"];
export type ServiceSlot = S["ServiceSlotResponse"];

const BUYER = "/api/buyer/v1";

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

const STATUS_TEXT: Record<string, string> = {
  PENDING_SCHEDULE: "Waiting for you to book",
  SCHEDULED: "Booked",
  DISPATCHED: "Provider assigned",
  IN_PROGRESS: "In progress",
  COMPLETED: "Completed",
  FAILED: "Could not be completed",
  CANCELLED: "Canceled",
};

export function serviceStatusText(status?: string): string {
  return (status && STATUS_TEXT[status]) || "Service";
}

/** 时段展示：2026-11-08 · 8:00 AM – 12:00 PM（服务地时间）。 */
export function slotText(s: { date?: string; start?: string; end?: string }): string {
  const t = (v?: string) => {
    if (!v) return "";
    const [h, m] = v.split(":").map(Number);
    const suffix = h >= 12 ? "PM" : "AM";
    const hour = h % 12 === 0 ? 12 : h % 12;
    return `${hour}:${String(m ?? 0).padStart(2, "0")} ${suffix}`;
  };
  // 业务日期（yyyy-MM-dd）按 UTC 解析避免时区偏移；买家看到美式日期（功能验证 #398）
  const d = s.date
    ? new Date(`${s.date}T00:00:00Z`).toLocaleDateString("en-US", { weekday: "short", month: "short", day: "numeric", timeZone: "UTC" })
    : "";
  return `${d} · ${t(s.start)} – ${t(s.end)}`;
}

/** 退货时已完工服务费的规则（购买前公示）。 */
export function completedRefundText(rule?: string): string {
  if (rule === "ALWAYS") return "If you return the item, a completed service is refunded too.";
  if (rule === "NEVER") return "A completed service isn't refunded if you return the item.";
  return "A completed service is refunded only if the item is returned because of a defect, damage, or our mistake.";
}
