import { request, type AdminComponents } from "@yuanyuan/api-client";
import { t } from "../../i18n";

type S = AdminComponents["schemas"];
export type ShipDeliveryRow = S["ShipDeliveryRow"];
export type ShipDeliveryPage = S["ShipDeliveryPage"];
export type ShipLabelOutcome = S["ShipLabelOutcome"];
export type ShipLabelOverride = S["ShipLabelOverride"];
export type ShipPackageRow = S["ShipPackageRow"];
export type ShipScanResult = S["ShipScanResult"];
export type ShipReturnReceiveResult = S["ShipReturnReceiveResult"];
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
  /** 打印面单或拣货单，分开出文件：面单机只需要面单那一页（cn-#161）。 */
  merge: (packageNos: string[], content: "LABEL" | "PICK_LIST") =>
    request<S["ShipMergeResult"]>(`${base}/labels/merge`, { method: "POST", body: { packageNos, content } }),
  voidLabel: (packageNo: string) => request<void>(`${base}/packages/${encodeURIComponent(packageNo)}/void`, { method: "POST" }),
  scan: (trackingNo: string) => request<ShipScanResult>(`${base}/outbound/scan`, { method: "POST", body: { trackingNo } }),
  /** 退回签收（承运商退回发件人的包裹到仓，变更 iteration-5 #747）：与扫码出库分开。 */
  receiveReturn: (trackingNo: string) =>
    request<ShipReturnReceiveResult>(`${base}/return-to-sender/receive`, { method: "POST", body: { trackingNo } }),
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
  PENDING_LABEL: t("待打单"),
  LABEL_FAILED: t("打单异常"),
  LABELED: t("已打单待出库"),
  TO_HANDOVER: t("待交接"),
  SHIPPED: t("已发货"),
  TO_SHIP: t("商家配送 · 待发货"),
  OVERDUE: t("已迟发"),
  SHIPPED_NO_PICKUP: t("发货无揽收"),
  RISK_HOLD: t("待复核（改地址 / 测试单）"),
  DISPUTE_HOLD: t("拒付暂停"),
  RESHIP: t("补发单"),
};

export const FAIL_REASON_LABELS: Record<string, string> = {
  ADDRESS_INVALID: t("地址无效"),
  MISSING_WEIGHT: t("商品缺重量"),
  NO_PACKAGING: t("无合适箱规"),
  NO_RATE: t("无可用承运服务"),
  INSUFFICIENT_BALANCE: t("面单余额不足"),
  CARRIER_REJECTED: t("承运商拒收"),
  PROVIDER_ERROR: t("物流渠道异常"),
  RESTRICTED: t("配送限制"),
  AFTERSALE_HOLD: t("售后暂停"),
  RISK_HOLD: t("待复核（改地址 / 测试单）"),
  DISPUTE_HOLD: t("拒付暂停"),
};

export const STATUS_LABELS: Record<string, string> = {
  PENDING_LABEL: t("待打单"),
  PENDING_SELLER_SHIP: t("待商家发货"),
  PENDING_PICKUP_PREP: t("自提备货中"),
  READY_FOR_PICKUP: t("待取货"),
  PENDING_INSTANT_PREP: t("即时配送备货中"),
  READY_FOR_RIDER: t("等骑手取货"),
  LABELED: t("已打单"),
  PARTIALLY_SHIPPED: t("部分发货"),
  SHIPPED: t("已发货"),
  DELIVERED: t("已签收"),
  INTERCEPTED: t("已拦截"),
  CANCELLED: t("已取消"),
};

/** 服务代码的可读写法：USPS_GROUND_ADVANTAGE → USPS Ground Advantage（后台验收 2026-12-18：列里原样拼代码难读）。 */
export function serviceText(code?: string): string {
  if (!code) return "";
  const carriers: Record<string, string> = { USPS: "USPS", UPS: "UPS", FEDEX: "FedEx", DHL: "DHL" };
  return code
    .split("_")
    .map((w, i) => (i === 0 && carriers[w]) || (/^\d/.test(w) ? w.toLowerCase() : w.charAt(0) + w.slice(1).toLowerCase()))
    .join(" ");
}

/** CSV 行校验（前端预检，后端仍逐行校验）：deliveryNo,carrierCode,trackingNo,itemId,quantity。 */
export function csvRowCount(csv: string): number {
  return csv
    .split(/\r?\n/)
    .map((l) => l.trim())
    .filter((l) => l && !/^deliveryno/i.test(l)).length;
}
