import { newIdempotencyKey, request, type AdminComponents } from "@yuanyuan/api-client";
import { t } from "../../i18n";

type S = AdminComponents["schemas"];
export type PickupOrder = S["PickupDeskOrder"];
export type PickupLabel = S["PickupDeskLabel"];
export type PickupPage = S["PageResultPickupDeskOrder"];
export type PickupStore = S["PickupDeskStore"];
export type PickupContact = S["PickupContactView"];

const base = "/api/admin/v1/fulfillment/pickups";
const one = (deliveryNo: string | undefined, action: string) => `${base}/${encodeURIComponent(deliveryNo ?? "")}/${action}`;

/** 门店自提（变更 cn-#144，设计 24 页 §5.4、§5.5）。 */
export const pickupApi = {
  stores: () => request<PickupStore[]>(`${base}/stores`),
  list: (params: { storeId?: string; tab: string; keyword?: string; page: number }) => {
    const q = new URLSearchParams({ tab: params.tab, page: String(params.page), size: "20" });
    if (params.storeId) q.set("storeId", params.storeId);
    if (params.keyword) q.set("keyword", params.keyword);
    return request<PickupPage>(`${base}?${q.toString()}`);
  },
  ready: (no: string | undefined, packageCount: number, dueAmount?: string) =>
    request<PickupLabel>(one(no, "ready"), { method: "POST", body: { packageCount, dueAmount } }),
  relabel: (no: string | undefined) => request<PickupLabel>(one(no, "label"), { method: "POST" }),
  unavailable: (no: string | undefined, unsellableItemIds: string[], reason: string) =>
    request<void>(one(no, "unavailable"), { method: "POST", body: { unsellableItemIds, reason } }),
  lookup: (body: { storeId: string; token?: string; code?: string; phoneLast4?: string }) =>
    request<PickupOrder>(`${base}/lookup`, { method: "POST", body }),
  handOver: (no: string | undefined, storeId: string, dueCollected: boolean) =>
    request<void>(one(no, "hand-over"), { method: "POST", body: { storeId, dueCollected } }),
  refundDifference: (orderNo: string | undefined, itemId: string, amount: string, idempotencyKey: string) =>
    request<void>(`${base}/orders/${encodeURIComponent(orderNo ?? "")}/refund-difference`, {
      method: "POST",
      idempotencyKey,
      body: { itemId, amount },
    }),
  newKey: () => newIdempotencyKey(),
  record: (no: string | undefined, reason: string) => request<void>(one(no, "record"), { method: "POST", body: { reason } }),
  closeUncollected: (no: string | undefined, reason: string) =>
    request<void>(one(no, "close-uncollected"), { method: "POST", body: { reason } }),
  extend: (no: string | undefined, days: number) => request<void>(one(no, "extend"), { method: "POST", body: { days } }),
  contact: (no: string | undefined) => request<PickupContact>(one(no, "contact/reveal"), { method: "POST" }),
  confirmExpired: (no: string | undefined) => request<void>(one(no, "confirm-expired"), { method: "POST" }),
};

/** 现在不能交货的原因。 */
export const PICKUP_BLOCK_LABELS: Record<string, string> = {
  NOT_READY: t("还没有备好"),
  WRONG_STORE: t("不是本门店的自提单"),
  EXPIRED: t("已过最晚取货时间，请先延长"),
  REFUNDING: t("正在退款，不能交货"),
  CANCEL_REQUESTED: t("买家已申请取消：包裹还在就确认退款，已被取走请补记交货"),
  HOLD: t("有售后、争议或复核在处理，暂不能交货"),
  CLOSED: t("已交货或已取消"),
};

export const PICKUP_METHOD_LABELS: Record<string, string> = {
  STAFF_CODE: t("店员核对取货码"),
  SELF_SCAN: t("买家自助扫码"),
  STAFF_RECORDED: t("店员补记"),
  UNCOLLECTED: t("逾期未取结案"),
};

/** 打印包裹标签：100×150 毫米，与顺丰面单同一种纸、同一台打印机；每件一张，只有门店、取货号、件序和二维码，不含买家信息。 */
export function printLabels(label: PickupLabel, storeName: string, qrSvg: string) {
  const frame = document.createElement("iframe");
  frame.style.cssText = "position:fixed;width:0;height:0;border:0";
  document.body.appendChild(frame);
  const doc = frame.contentDocument;
  const win = frame.contentWindow;
  if (!doc || !win) return;
  const style = doc.createElement("style");
  style.textContent =
    "@page{size:100mm 150mm;margin:0}body{margin:0;font-family:sans-serif;text-align:center}" +
    "section{box-sizing:border-box;width:100mm;height:149mm;padding:10mm 5mm;overflow:hidden;break-after:page}" +
    "section:last-child{break-after:auto}h1{font-size:22mm;line-height:1.1;margin:3mm 0}p{margin:2mm 0;font-size:6mm}svg{width:60mm;height:60mm}";
  doc.head.appendChild(style);
  const total = label.packageCount ?? 1;
  for (let i = 1; i <= total; i++) {
    const page = doc.createElement("section");
    const line = (tag: string, text: string) => {
      const el = doc.createElement(tag);
      el.textContent = text;
      page.appendChild(el);
    };
    line("p", storeName);
    line("h1", label.pickupNo ?? "");
    line("p", `${i} / ${total}`);
    page.insertAdjacentHTML("beforeend", qrSvg);
    if (label.selfService) line("p", t("请用微信扫一扫，自助取件"));
    doc.body.appendChild(page);
  }
  win.addEventListener("afterprint", () => frame.remove());
  win.focus();
  win.print();
}
