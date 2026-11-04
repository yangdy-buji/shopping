import { request, type AdminComponents } from "@yuanyuan/api-client";

type S = AdminComponents["schemas"];
export type ShipDeliveryRow = S["ShipDeliveryRow"];
export type ShipDeliveryPage = S["ShipDeliveryPage"];
export type ShipLabelOutcome = S["ShipLabelOutcome"];
export type ShipLabelOverride = S["ShipLabelOverride"];
export type ShipPackageRow = S["ShipPackageRow"];
export type ShipScanResult = S["ShipScanResult"];
export type ShipHandover = S["ShipHandover"];
export type ShipCarrier = S["ShipCarrier"];
export type ShipManualRequest = S["ShipManualRequest"];
export type ShipImportResult = S["ShipImportResult"];
export type ShipDelayNotice = S["ShipDelayNotice"];

const base = "/api/admin/v1/fulfillment";

function qs(params: Record<string, string | number | undefined>): string {
  const p = new URLSearchParams();
  Object.entries(params).forEach(([k, v]) => {
    if (v !== undefined && v !== "") p.set(k, String(v));
  });
  return p.toString();
}

/** 发货中心接口（fulfillment:ship；风控解除 fulfillment:risk_review）。 */
export const shippingApi = {
  deliveries: (tab: string, keyword: string | undefined, page: number, size = 20) =>
    request<ShipDeliveryPage>(`${base}/deliveries?${qs({ tab, keyword, page, size })}`),
  packages: (orderNo: string) => request<ShipPackageRow[]>(`${base}/orders/${encodeURIComponent(orderNo)}/packages`),
  /** FTC 延迟通知记录与买家回复（fulfillment:ship 或 trade:order:read）。 */
  delayNotices: (orderNo: string) => request<ShipDelayNotice[]>(`${base}/orders/${encodeURIComponent(orderNo)}/delay-notices`),
  batchLabels: (deliveryNos: string[], overrides: ShipLabelOverride[] = []) =>
    request<ShipLabelOutcome[]>(`${base}/labels/batch`, { method: "POST", body: { deliveryNos, overrides } }),
  merge: (packageNos: string[]) => request<S["ShipMergeResult"]>(`${base}/labels/merge`, { method: "POST", body: { packageNos } }),
  voidLabel: (packageNo: string) => request<void>(`${base}/packages/${encodeURIComponent(packageNo)}/void`, { method: "POST" }),
  scan: (trackingNo: string) => request<ShipScanResult>(`${base}/outbound/scan`, { method: "POST", body: { trackingNo } }),
  handovers: () => request<ShipHandover[]>(`${base}/handovers`),
  createHandover: (warehouseId: string, carrierCode: string) =>
    request<ShipHandover>(`${base}/handovers`, { method: "POST", body: { warehouseId, carrierCode } }),
  releaseRisk: (deliveryNo: string) =>
    request<void>(`${base}/deliveries/${encodeURIComponent(deliveryNo)}/risk-release`, { method: "POST" }),
  carriers: () => request<ShipCarrier[]>(`${base}/carriers`),
  registerShipBy: (deliveryNo: string, newShipBy: string, reason?: string) =>
    request<void>(`${base}/deliveries/${encodeURIComponent(deliveryNo)}/ship-by`, {
      method: "POST",
      body: { newShipBy, reason },
    }),
  shipBySeller: (deliveryNo: string, body: ShipManualRequest) =>
    request<S["ShipManualResult"]>(`${base}/deliveries/${encodeURIComponent(deliveryNo)}/ship`, { method: "POST", body }),
  importTracking: (csv: string) => request<ShipImportResult>(`${base}/tracking-imports`, { method: "POST", body: { csv } }),
};

export const TAB_LABELS: Record<string, string> = {
  PENDING_LABEL: "待打单",
  LABEL_FAILED: "打单异常",
  LABELED: "已打单待出库",
  TO_HANDOVER: "待交接",
  SHIPPED: "已发货",
  TO_SHIP: "商家配送 · 待发货",
  OVERDUE: "已迟发",
  SHIPPED_NO_PICKUP: "发货无揽收",
  RISK_HOLD: "改地址待复核",
  DISPUTE_HOLD: "拒付暂停",
  RESHIP: "补发单",
};

export const FAIL_REASON_LABELS: Record<string, string> = {
  ADDRESS_INVALID: "地址无效",
  MISSING_WEIGHT: "商品缺重量",
  NO_PACKAGING: "无合适箱规",
  NO_RATE: "无可用承运服务",
  INSUFFICIENT_BALANCE: "面单余额不足",
  CARRIER_REJECTED: "承运商拒收",
  PROVIDER_ERROR: "物流渠道异常",
  RESTRICTED: "配送限制",
  AFTERSALE_HOLD: "售后暂停",
  RISK_HOLD: "改地址待复核",
  DISPUTE_HOLD: "拒付暂停",
};

export const STATUS_LABELS: Record<string, string> = {
  PENDING_LABEL: "待打单",
  PENDING_SELLER_SHIP: "待商家发货",
  LABELED: "已打单",
  PARTIALLY_SHIPPED: "部分发货",
  SHIPPED: "已发货",
  DELIVERED: "已签收",
  INTERCEPTED: "已拦截",
  CANCELLED: "已取消",
};

/** CSV 行校验（前端预检，后端仍逐行校验）：deliveryNo,carrierCode,trackingNo,itemId,quantity。 */
export function csvRowCount(csv: string): number {
  return csv
    .split(/\r?\n/)
    .map((l) => l.trim())
    .filter((l) => l && !/^deliveryno/i.test(l)).length;
}
