import { request, type AdminComponents } from "@yuanyuan/api-client";
import { t } from "../../i18n";

type S = AdminComponents["schemas"];
export type InstantOrder = S["InstantDeskOrder"];
export type InstantPage = S["PageResultInstantDeskOrder"];
export type InstantStore = S["InstantDeskStore"];
export type InstantContact = S["InstantContactView"];
export type InstantRider = S["InstantRiderView"];

const base = "/api/admin/v1/fulfillment/instant";
const post = <T>(deliveryNo: string | undefined, action: string, body?: unknown) =>
  request<T>(`${base}/${encodeURIComponent(deliveryNo ?? "")}/${action}`, { method: "POST", body });

/** 同城即时配送（变更 cn-#170，设计 24 页 §6.3）。 */
export const instantApi = {
  stores: () => request<InstantStore[]>(`${base}/stores`),
  list: (params: { storeId?: string; tab: string; keyword?: string; page: number }) => {
    const q = new URLSearchParams({ tab: params.tab, page: String(params.page), size: "20" });
    if (params.storeId) q.set("storeId", params.storeId);
    if (params.keyword) q.set("keyword", params.keyword);
    return request<InstantPage>(`${base}?${q.toString()}`);
  },
  ready: (no: string | undefined, packageCount: number) => post<void>(no, "ready", { packageCount }),
  redial: (no: string | undefined) => post<void>(no, "redial"),
  stopRider: (no: string | undefined) => post<void>(no, "stop-rider"),
  confirmNoRider: (no: string | undefined, reason: string) => post<void>(no, "confirm-no-rider", { reason }),
  undeliverable: (no: string | undefined, unsellableItemIds: string[], reason: string) =>
    post<void>(no, "undeliverable", { unsellableItemIds, reason }),
  recordDelivered: (no: string | undefined, reason: string) => post<void>(no, "record-delivered", { reason }),
  contact: (no: string | undefined) => post<InstantContact>(no, "contact/reveal"),
  rider: (no: string | undefined) => post<InstantRider>(no, "rider/reveal"),
};

export const RIDER_LABELS: Record<string, string> = {
  CALLING: t("准备叫骑手"),
  SENDING: t("正在叫骑手"),
  UNKNOWN: t("叫骑手结果不明"),
  PENDING: t("等骑手接单"),
  ACCEPTED: t("骑手已接单"),
  ARRIVED: t("骑手已到店"),
  DELIVERING: t("配送中"),
  DELIVERED: t("已送达"),
  RETURNED: t("已退回门店"),
  CANCELLED: t("骑手已取消"),
  FAILED: t("没叫成"),
};

/** 要店员处理的原因，以及该怎么做。 */
export const ATTENTION_LABELS: Record<string, { title: string; hint: string }> = {
  NO_RIDER: { title: t("一直没人接单"), hint: t("可以继续等、重叫，或整单退款。想自己送先点“不叫骑手了”。") },
  CALL_FAILED: { title: t("没叫到骑手"), hint: t("处理好原因后重叫，或自己送、整单退款。") },
  CALL_UNKNOWN: {
    title: t("不确定有没有叫到骑手"),
    hint: t("先向配送公司核实。确实没有骑手时点“核实没有骑手”，再重叫；不核实就重叫可能叫来两个骑手。"),
  },
  RIDER_CANCELLED: { title: t("骑手已取消"), hint: t("可以重叫、自己送，或整单退款。") },
  RECALL_REFUSED: {
    title: t("配送公司不肯撤回骑手"),
    hint: t("骑手可能已经取货。请联系配送公司；确实没有骑手时点“核实没有骑手”。"),
  },
  RETURNED: { title: t("没送到，货已退回门店"), hint: t("请联系买家。再次送到后点“记已送到”，不送了请在售后里退款。") },
  FAILED_ON_WAY: { title: t("骑手取货后配送失败"), hint: t("请联系配送公司和买家。已送到请点“记已送到”，没送到请在售后里退款。") },
  EXTRA_RIDER: { title: t("多出一个骑手"), hint: t("这一单已取消或已重叫，却又有骑手接单。请联系配送公司撤回。") },
};

export const RIDER_REASON_LABELS: Record<string, string> = {
  INSUFFICIENT_BALANCE: t("配送账户余额不足"),
  NOT_ENABLED: t("配送公司还没开通"),
  STORE_NOT_APPROVED: t("门店还没通过配送公司审核"),
  OUT_OF_RANGE: t("超出配送范围"),
  OVERWEIGHT: t("超重"),
  NO_COURIER: t("附近没有可用骑手"),
  ADDRESS_INVALID: t("门店或收货地址缺地图位置"),
  TOO_LATE: t("骑手已取货，撤不回"),
  TOO_EXPENSIVE: t("报价超过单次上限"),
  NO_RIDER_CONFIRMED: t("门店已核实没有骑手"),
  STOPPED_BY_STORE: t("门店改为自己送"),
  REQUEST_INVALID: t("配送公司不接受这一单"),
  OTHER: t("其他原因"),
};
