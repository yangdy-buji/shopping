import { type AdminComponents, newIdempotencyKey, request } from "@yuanyuan/api-client";

type S = AdminComponents["schemas"];
export type ManualPo = S["ManualPoResponse"];
export type ManualCarrier = S["ManualCarrier"];
export type ManualShipTo = S["ManualShipToResponse"];
export type ManualTab = "AWAITING_ACCEPT" | "AWAITING_SHIPMENT" | "SHIPPED";

const base = "/api/admin/v1/supply/manual";
const po = (poNo: string, suffix = "") => `${base}/purchase-orders/${encodeURIComponent(poNo)}${suffix}`;

/** 人工采购单（平台 SPI 计划 S4，权限 supply:operate；写操作带 Idempotency-Key）。 */
export const manualSupplyApi = {
  list: (tab: ManualTab) => request<ManualPo[]>(`${base}/purchase-orders?${new URLSearchParams({ tab, limit: "200" })}`),
  shipTo: (poNo: string) => request<ManualShipTo>(po(poNo, "/ship-to")),
  carriers: () => request<ManualCarrier[]>(`${base}/carriers`),
  accept: (poNo: string, body: S["ManualAcceptRequest"]) =>
    request<ManualPo>(po(poNo, "/accept"), { method: "POST", body, idempotencyKey: newIdempotencyKey() }),
  ship: (poNo: string, body: S["ManualShipRequest"]) =>
    request<ManualPo>(po(poNo, "/ship"), { method: "POST", body, idempotencyKey: newIdempotencyKey() }),
  delivered: (poNo: string) =>
    request<ManualPo>(po(poNo, "/delivered"), { method: "POST", idempotencyKey: newIdempotencyKey() }),
  reject: (poNo: string, reasonCode: string) =>
    request<ManualPo>(po(poNo, "/reject"), { method: "POST", body: { reasonCode }, idempotencyKey: newIdempotencyKey() }),
};
