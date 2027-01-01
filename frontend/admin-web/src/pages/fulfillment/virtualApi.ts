import { request, type AdminComponents } from "@yuanyuan/api-client";
import { t } from "../../i18n";

type S = AdminComponents["schemas"];
export type DeskStore = S["DeskStore"];
export type VoucherLookup = S["VoucherLookupResponse"];
export type VoucherRedemption = S["VoucherRedemptionResponse"];
export type VoucherRedemptionRow = S["VoucherRedemptionRow"];
export type RedemptionPage = S["PageResultVoucherRedemptionRow"];
export type CredentialPoolRow = S["CredentialPoolRow"];
export type CredentialPoolItem = S["CredentialPoolItem"];
export type CredentialItemPage = S["PageResultCredentialPoolItem"];
export type CredentialImportResult = S["CredentialImportResponse"];
export type VirtualFailureRow = S["VirtualFailureRow"];
export type StoreItem = S["StoreItem"];
export type StoreSaveRequest = S["StoreSaveRequest"];
export type StorePhoto = S["StorePhoto"];
export type StoreInstant = S["StoreInstant"];
type UploadTicket = S["UploadTicket"];
export type StoreHours = S["StoreHours"];
export type StoreWarehouseOption = S["StoreWarehouseOption"];

const voucherBase = "/api/admin/v1/fulfillment/vouchers";
const credentialBase = "/api/admin/v1/fulfillment/credentials";
const storeBase = "/api/admin/v1/merchant/stores";

/** 核销台（服务券；迭代 5 切片 5A）。 */
export const voucherDeskApi = {
  stores: () => request<DeskStore[]>(`${voucherBase}/stores`),
  lookup: (body: { storeId: string; redeemToken?: string; backupCode?: string; phoneLast4?: string }) =>
    request<VoucherLookup>(`${voucherBase}/lookup`, { method: "POST", body }),
  redeem: (body: { requestId: string; voucherNo: string; storeId: string; uses: number; deviceId?: string }) =>
    request<VoucherRedemption>(`${voucherBase}/redeem`, { method: "POST", body }),
  reverse: (redemptionNo: string) =>
    request<void>(`${voucherBase}/redemptions/${encodeURIComponent(redemptionNo)}/reverse`, { method: "POST" }),
  redemptions: (params: { storeId?: string; voucherNo?: string; page?: number }) => {
    const q = new URLSearchParams();
    if (params.storeId) q.set("storeId", params.storeId);
    if (params.voucherNo) q.set("voucherNo", params.voucherNo);
    q.set("page", String(params.page ?? 1));
    q.set("size", "20");
    return request<RedemptionPage>(`${voucherBase}/redemptions?${q.toString()}`);
  },
};

/** 凭证池（数字凭证；迭代 5 切片 5A）。 */
export const credentialApi = {
  pools: () => request<CredentialPoolRow[]>(credentialBase),
  importCodes: (body: { offerId: string; batchNo: string; codes: string }) =>
    request<CredentialImportResult>(`${credentialBase}/imports`, { method: "POST", body }),
  items: (offerId: string, status?: string, page = 1) =>
    request<CredentialItemPage>(
      `${credentialBase}/${encodeURIComponent(offerId)}/items?page=${page}&size=20${status ? `&status=${status}` : ""}`,
    ),
  voidItem: (poolId: string) => request<void>(`${credentialBase}/items/${encodeURIComponent(poolId)}/void`, { method: "POST" }),
  failures: () => request<VirtualFailureRow[]>(`${credentialBase}/failures`),
  retry: (orderNo: string) => request<void>(`${credentialBase}/failures/${encodeURIComponent(orderNo)}/retry`, { method: "POST" }),
};

/** 门店管理（服务券适用门店）。 */
export const storeApi = {
  list: () => request<StoreItem[]>(storeBase),
  pickupWarehouses: () => request<StoreWarehouseOption[]>(`${storeBase}/pickup-warehouses`),
  create: (body: StoreSaveRequest) => request<StoreItem>(storeBase, { method: "POST", body }),
  update: (id: string, body: StoreSaveRequest) => request<StoreItem>(`${storeBase}/${id}`, { method: "PUT", body }),
  uploadPhoto: (file: File) =>
    request<UploadTicket>(`${storeBase}/photos/uploads`, { method: "POST", body: { fileName: file.name, contentType: file.type, sizeBytes: file.size } }),
};

/** 不可核销原因（后端变体 → 中文）。 */
export const REDEEM_BLOCK_LABELS: Record<string, string> = {
  expired: t("已过期"),
  closed: t("已退款"),
  usedUp: t("次数已用完"),
  notStarted: t("尚未生效"),
  storeNotEligible: t("本门店不适用"),
  refunding: t("剩余次数退款中"),
  perRedemption: t("超过单次上限"),
  insufficient: t("剩余次数不足"),
};

/** 发放异常：履约类型（FulfillmentType）与失败原因码（fulfillment_order.last_error，VirtualFulfiller.markFailed 写入；变更 iteration-5 #758）。 */
export const FULFILLMENT_TYPE_LABELS: Record<string, string> = {
  PHYSICAL: t("实物"),
  VOUCHER: t("服务券"),
  CREDENTIAL: t("数字凭证"),
  SERVICE_APPOINTMENT: t("预约服务"),
};
export const VIRTUAL_FAILURE_LABELS: Record<string, string> = {
  FUL_CREDENTIAL_POOL_EMPTY: t("凭证池已空，请补货"),
  FUL_CONFIG_INVALID: t("商品的券 / 凭证设置无效"),
};

export const POOL_STATUS_LABELS: Record<string, string> = { AVAILABLE: t("可用"), ALLOCATED: t("已分配"), VOIDED: t("已作废") };

/** 每次核销生成新的幂等键（重复提交同一键返回上次结果）。 */
export function newRequestId(): string {
  return `rd-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`;
}
