import { moneyText } from "../../site";
import { type AdminComponents, newIdempotencyKey, request } from "@yuanyuan/api-client";
import { hasPermission } from "../../menu";
import { t } from "../../i18n";
import { useStaffSession } from "../../session";
import { formatSiteTime } from "../../siteTime";

type S = AdminComponents["schemas"];
export type ManualPo = S["ManualPoResponse"];
export type ManualCarrier = S["ManualCarrier"];
export type ManualShipTo = S["ManualShipToResponse"];
export type ManualTab = "AWAITING_ACCEPT" | "AWAITING_SHIPMENT" | "SHIPPED";

export type Supplier = S["SupSupplierResponse"];
export type SupplierRequest = S["SupSupplierRequest"];
export type SupplierUpdate = S["SupSupplierUpdateRequest"];
export type Connection = S["SupConnectionResponse"];
export type ConnectionUpdate = S["SupConnectionUpdateRequest"];
export type WarehouseOption = S["SupWarehouseOption"];
export type SourceProduct = S["SupSourceProductResponse"];
export type SourceProductRequest = S["SupSourceProductRequest"];
export type CatalogSearch = S["SupCatalogSearchResponse"];
export type CurationReport = S["SupCurationReport"];
export type ListingCategory = S["SupListingCategory"];
export type ListingDraft = S["SupListingDraft"];
export type ListingSubmit = S["SupListingSubmitResponse"];
export type Binding = S["SupBindingResponse"];
export type BindingRequest = S["SupBindingRequest"];
export type PoBoard = S["SupPoBoard"];
export type PoSummary = S["SupPoSummary"];
export type PoDetail = S["SupPoDetail"];
export type SupplyException = S["SupException"];
export type ExceptionResolve = S["SupExceptionResolveRequest"];
export type DeliveryIssue = S["SupDeliveryIssue"];
export type CarrierMapping = S["SupCarrierMapping"];
export type CarrierMappingRequest = S["SupCarrierMappingRequest"];
export type CarrierOption = S["SupCarrierOption"];
export type SupplyHealth = S["SupHealth"];
export type SupplyClaim = S["SupClaim"];
export type ClaimSubmit = S["SupClaimSubmitRequest"];
export type ClaimOffline = S["SupClaimOfflineRequest"];
export type SupplierWallet = S["SupWallet"];
export type ReconDiff = S["SupReconDiff"];

const base = "/api/admin/v1/supply";
const manualBase = `${base}/manual`;
const po = (poNo: string, suffix = "") => `${manualBase}/purchase-orders/${encodeURIComponent(poNo)}${suffix}`;
const qs = (p: Record<string, string | number | boolean | undefined | null>) =>
  new URLSearchParams(Object.entries(p).filter(([, v]) => v !== undefined && v !== null && v !== "").map(([k, v]) => [k, String(v)])).toString();
const post = <T>(path: string, body?: unknown) => request<T>(path, { method: "POST", body, idempotencyKey: newIdempotencyKey() });
const put = <T>(path: string, body?: unknown) => request<T>(path, { method: "PUT", body, idempotencyKey: newIdempotencyKey() });

/** 人工采购单（平台 SPI 计划 S4，权限 supply:operate；写操作带 Idempotency-Key）。 */
export const manualSupplyApi = {
  list: (tab: ManualTab) => request<ManualPo[]>(`${manualBase}/purchase-orders?${new URLSearchParams({ tab, limit: "200" })}`),
  shipTo: (poNo: string) => request<ManualShipTo>(po(poNo, "/ship-to")),
  carriers: () => request<ManualCarrier[]>(`${manualBase}/carriers`),
  accept: (poNo: string, body: S["ManualAcceptRequest"]) => post<ManualPo>(po(poNo, "/accept"), body),
  ship: (poNo: string, body: S["ManualShipRequest"]) => post<ManualPo>(po(poNo, "/ship"), body),
  delivered: (poNo: string) => post<ManualPo>(po(poNo, "/delivered")),
  reject: (poNo: string, reasonCode: string) => post<ManualPo>(po(poNo, "/reject"), { reasonCode }),
  stock: (body: S["ManualStockRequest"]) => post<S["ManualStockResponse"]>(`${manualBase}/stock`, body),
};

/** 供应链管理后台（平台 SPI 计划 S8）：读 supply:read，维护 supply:manage，采购单与工单处理 supply:operate。 */
export const supplyApi = {
  suppliers: () => request<Supplier[]>(`${base}/suppliers`),
  createSupplier: (body: SupplierRequest) => post<Supplier>(`${base}/suppliers`, body),
  updateSupplier: (id: string, body: SupplierUpdate) => put<Supplier>(`${base}/suppliers/${id}`, body),
  supplierStatus: (id: string, status: string) => post<Supplier>(`${base}/suppliers/${id}/status`, { status }),
  supplierWarehouses: () => request<WarehouseOption[]>(`${base}/supplier-warehouses`),
  connections: (supplierId: string) => request<Connection[]>(`${base}/suppliers/${supplierId}/connections`),
  availableConnections: (supplierId: string) => request<string[]>(`${base}/suppliers/${supplierId}/available-connections`),
  createConnection: (supplierId: string, body: S["SupConnectionRequest"]) => post<Connection>(`${base}/suppliers/${supplierId}/connections`, body),
  updateConnection: (supplierId: string, id: string, body: ConnectionUpdate) => put<Connection>(`${base}/suppliers/${supplierId}/connections/${id}`, body),
  connectionStatus: (supplierId: string, id: string, status: string) =>
    post<Connection>(`${base}/suppliers/${supplierId}/connections/${id}/status`, { status }),

  sourceProducts: (p: { supplierId?: string; curationStatus?: string }) => request<SourceProduct[]>(`${base}/source-products?${qs({ ...p, limit: 200 })}`),
  importSourceProduct: (body: SourceProductRequest) => post<SourceProduct>(`${base}/source-products`, body),
  search: (p: { supplierId: string; keyword?: string; categoryId?: string; page?: number }) => request<CatalogSearch>(`${base}/catalog/search?${qs(p)}`),
  importFromCatalog: (supplierId: string, extProductId: string) => post<SourceProduct>(`${base}/catalog/import`, { supplierId, extProductId }),
  product: (id: string) => request<SourceProduct>(`${base}/catalog/${id}`),
  checks: (id: string) => request<CurationReport>(`${base}/catalog/${id}/checks`),
  approve: (id: string) => post<SourceProduct>(`${base}/catalog/${id}/approve`),
  reject: (id: string, note: string) => post<SourceProduct>(`${base}/catalog/${id}/reject`, { note }),
  listingCategories: (q: string) => request<ListingCategory[]>(`${base}/catalog/listing-categories?${qs({ q })}`),
  listingDraft: (id: string, categoryId: string) => request<ListingDraft>(`${base}/catalog/${id}/listing-draft?${qs({ categoryId })}`),
  listingSubmit: (id: string, markdown: string) => post<ListingSubmit>(`${base}/catalog/${id}/listing-submissions`, { markdown }),

  bindings: (p: { supplierId?: string; offerId?: string }) => request<Binding[]>(`${base}/bindings?${qs(p)}`),
  bind: (body: BindingRequest) => post<Binding>(`${base}/bindings`, body),
  unbind: (b: Binding) => post<Binding>(`${base}/bindings/${b.bindingId}/unbind?${qs({ offerId: b.offerId })}`),

  board: () => request<PoBoard>(`${base}/purchase-orders/board`),
  purchaseOrders: (p: { status?: string; supplierId?: string; keyword?: string }) => request<PoSummary[]>(`${base}/purchase-orders?${qs(p)}`),
  purchaseOrder: (poNo: string) => request<PoDetail>(`${base}/purchase-orders/${encodeURIComponent(poNo)}`),

  exceptions: (p: { status?: string; type?: string }) => request<SupplyException[]>(`${base}/exceptions?${qs(p)}`),
  claim: (e: SupplyException) => post<SupplyException>(`${base}/exceptions/${e.id}/claim`, { version: e.version }),
  resolve: (id: string, body: ExceptionResolve) => post<SupplyException>(`${base}/exceptions/${id}/resolve`, body),
  deliveryIssues: (issue?: string) => request<DeliveryIssue[]>(`${base}/delivery-issues?${qs({ issue })}`),
  retryHandoff: (deliveryNo: string) => post<DeliveryIssue>(`${base}/delivery-issues/${encodeURIComponent(deliveryNo)}/retry-handoff`),
  resolveDeliveryIssue: (deliveryNo: string, note: string) => post<DeliveryIssue>(`${base}/delivery-issues/${encodeURIComponent(deliveryNo)}/resolve`, { note }),

  carrierMappings: (supplierId: string) => request<CarrierMapping[]>(`${base}/carrier-mappings?${qs({ supplierId })}`),
  platformCarriers: () => request<CarrierOption[]>(`${base}/carrier-mappings/carriers`),
  saveCarrierMapping: (body: CarrierMappingRequest) => post<CarrierMapping>(`${base}/carrier-mappings`, body),

  health: () => request<SupplyHealth>(`${base}/health`),

  claims: (status?: string) => request<SupplyClaim[]>(`${base}/claims?${qs({ status, limit: 200 })}`),
  submitClaim: (claimNo: string, body: ClaimSubmit) => post<SupplyClaim>(`${base}/claims/${encodeURIComponent(claimNo)}/submit`, body),
  cancelClaim: (claimNo: string) => post<SupplyClaim>(`${base}/claims/${encodeURIComponent(claimNo)}/cancel`),
  replyClaim: (claimNo: string, message: string) => post<SupplyClaim>(`${base}/claims/${encodeURIComponent(claimNo)}/reply`, { message, evidenceUrls: [] }),
  offlineClaim: (claimNo: string, body: ClaimOffline) => post<SupplyClaim>(`${base}/claims/${encodeURIComponent(claimNo)}/offline-result`, body),

  wallets: () => request<SupplierWallet[]>(`${base}/finance/wallets`),
  reconDiffs: (status?: string) => request<ReconDiff[]>(`${base}/finance/recon-diffs?${qs({ status, limit: 200 })}`),
  resolveDiff: (d: ReconDiff, outcome: string, note: string) =>
    post<ReconDiff>(`${base}/finance/recon-diffs/${d.id}/resolve`, { version: d.version, outcome, note }),
};

/** 当前员工的供应链权限（按钮显隐；接口仍由后端鉴权）。 */
export function useSupplyPerms() {
  const { data } = useStaffSession();
  const perms = new Set(data?.permissions ?? []);
  return {
    canManage: hasPermission("supply:manage", perms),
    canOperate: hasPermission("supply:operate", perms),
    canFinance: hasPermission("supply:finance", perms),
  };
}

// ---------------------------------------------------------------- 字典（dict.ts 的约定：各页字典放在各自的 *Api.ts）

export const SUPPLIER_STATUS: Record<string, string> = { ACTIVE: t("启用"), SUSPENDED: t("停用"), DISABLED: t("停用") };
export const HEALTH: Record<string, string> = { UNKNOWN: t("未知"), UP: t("正常"), ERROR: t("鉴权失败"), FROZEN: t("账号被封") };
export const CURATION: Record<string, string> = { CANDIDATE: t("候选"), APPROVED: t("已通过"), REJECTED: t("已驳回"), LISTED: t("已发品") };
export const CHECK_RESULT: Record<string, string> = { PASS: t("通过"), WARN: t("提示"), FAIL: t("不通过") };
export const CHECK_CODE: Record<string, string> = {
  CATEGORY: t("禁售类目"),
  BRAND: t("第三方品牌"),
  WEIGHT_DIMENSIONS: t("重量与尺寸"),
  STOCK: t("库存阈值"),
  LEAD_TIME: t("发货时效"),
  FEED: t("feed 必填项"),
};
export const PO_STATUS: Record<string, string> = {
  PENDING: t("待提交"),
  SUBMITTING: t("提交中"),
  AWAITING_PAYMENT: t("待付款"),
  AWAITING_FUNDS: t("待充值"),
  NEEDS_ACTION: t("需人工"),
  ACCEPTED: t("已受理"),
  IN_FULFILLMENT: t("履约中"),
  SHIPPED: t("已发货"),
  DELIVERED: t("已签收"),
  REJECTED: t("已拒绝"),
  CANCELLED: t("已取消"),
};
export const EXCEPTION_STATUS: Record<string, string> = { OPEN: t("待处理"), CLAIMED: t("处理中"), RESOLVED: t("已处理") };
export const EXCEPTION_TYPE: Record<string, string> = {
  NEEDS_ACTION: t("需人工"),
  UNKNOWN_OUTCOME: t("结果未知"),
  INVALID_REQUEST: t("请求被拒"),
  PRICE_ABOVE_MAX: t("价格超限"),
  AWAITING_FUNDS: t("余额不足"),
  PAYMENT_FAILED: t("付款失败"),
  PAID_NOT_ACCEPTED: t("已付款未受理"),
  CANCEL_INTERCEPT: t("人工拦截"),
  CARRIER_UNMAPPED: t("承运商未映射"),
  CONNECTION_AUTH: t("连接鉴权失败"),
  ACCOUNT_SUSPENDED: t("账号被封"),
  UNRECOGNIZED_EVENT: t("无法识别的推送"),
  INBOX_FAILED: t("推送处理失败"),
  SUPPLIER_CANCELLED: t("供应商取消"),
  STOCK_SYNC_FAILED: t("库存同步失败"),
  WEBHOOK_STALE: t("推送中断"),
  CLAIM_PENDING: t("待提交索赔"),
  COST_PAUSED: t("成本上涨暂停"),
  CLAIM_DEADLINE: t("索赔将到截止"),
  CLAIM_REJECTED: t("索赔被驳回"),
  RECON_DIFF: t("余额对账差异"),
  WALLET_LOW: t("余额低于水位"),
  WALLET_IDLE: t("余额长期无交易"),
};
export const RESOLUTION: Record<string, string> = { RETRY: t("重试"), SWITCH_SOURCE: t("换源"), CLOSE: t("关闭") };
export const DELIVERY_ISSUE: Record<string, string> = {
  HANDOFF_FAILED: t("交接失败"),
  OUT_OF_STOCK: t("缺货"),
  ADDRESS_UNREACHABLE: t("地址不可达"),
  PRODUCT_DELISTED: t("货源下架"),
  PRICE_CHANGED: t("货源涨价"),
  ACCOUNT_SUSPENDED: t("供应商账号被封"),
  NO_SOURCE: t("无可用货源"),
  OTHER: t("其他"),
  CARRIER_UNMAPPED: t("承运商未映射"),
  DELIVERY_UNCONFIRMED: t("超期未签收"),
};
export const PAYMENT_MODE: Record<string, string> = {
  PREPAID_WALLET: t("预付余额"),
  PAY_PER_ORDER: t("逐单付款"),
  CREDIT_TERMS: t("账期"),
  OFFLINE: t("线下"),
};
export const CLAIM_STATUS: Record<string, string> = {
  DRAFT: t("待提交"),
  SUBMITTED: t("已提交"),
  PROCESSING: t("处理中"),
  APPROVED: t("已同意"),
  REJECTED: t("已驳回"),
  COMPLETED: t("已完成"),
  CANCELLED: t("已取消"),
};
export const CLAIM_TYPE: Record<string, string> = { REFUND: t("退款"), RESHIP: t("补发"), RETURN: t("退货") };
export const SETTLEMENT_TYPE: Record<string, string> = {
  REFUND_TO_BALANCE: t("退回余额"),
  RECEIVABLE: t("应收（线下）"),
  RESHIP: t("补发"),
  REJECTED: t("驳回"),
};
export const DIFF_TYPE: Record<string, string> = {
  PO_UNPAID: t("采购单无扣款"),
  AMOUNT_MISMATCH: t("扣款金额不符"),
  CLAIM_UNREFUNDED: t("索赔未到账"),
  WALLET_ONLY: t("流水无对应单据"),
};
export const DIFF_STATUS: Record<string, string> = {
  PENDING_NEXT_DAY: t("待次日复核"),
  OPEN: t("待处理"),
  RESOLVED: t("已解决"),
  IGNORED: t("已忽略"),
  AUTO_CLOSED: t("已自动平账"),
};
export const FULFILLMENT_MODE: Record<string, string> = { DROPSHIP_TO_CONSUMER: t("直发买家"), SHIP_TO_WAREHOUSE: t("发往仓库") };

export const money = (m?: { amount?: string; currency?: string } | null) => moneyText(m, "-");
export const time = (s?: string | null) => (s ? formatSiteTime(s) : "-");
