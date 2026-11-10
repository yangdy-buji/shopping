import { request, newIdempotencyKey, type BuyerComponents } from "@yuanyuan/api-client";
import type { Translator } from "@/i18n/types";

type S = BuyerComponents["schemas"];
export type AfsEligibility = S["AfsEligibility"];
export type AfsResult = S["AfsResult"];
export type AfsDetail = S["AfsDetail"];
export type AfsPage = S["AfsPage"];
export type AfsSummary = S["AfsSummary"];
export type AfsLabel = S["AfsLabel"];
export type AfsApplyRequest = S["AfsApplyRequest"];
export type AfsNotReceivedRequest = S["AfsNotReceivedRequest"];

const BUYER = "/api/buyer/v1/aftersales";

/** 直传对象存储失败（展示文案由组件按 common.uploadFailed 取，不在 lib 写死英文）。 */
export class UploadError extends Error {
  constructor() {
    super("UPLOAD_FAILED");
  }
}

/** 售后接口（浏览器直接调用同域 /api/buyer，写操作带 Idempotency-Key）。 */
export const aftersaleApi = {
  eligibility: (orderNo: string, itemId: string) =>
    request<AfsEligibility>(`${BUYER}/eligibility?orderNo=${encodeURIComponent(orderNo)}&itemId=${encodeURIComponent(itemId)}`),
  apply: (body: AfsApplyRequest) => request<AfsResult>(BUYER, { method: "POST", body, idempotencyKey: newIdempotencyKey() }),
  notReceived: (body: AfsNotReceivedRequest) =>
    request<AfsResult>(`${BUYER}/not-received`, { method: "POST", body, idempotencyKey: newIdempotencyKey() }),
  list: (page = 1, orderNo?: string) =>
    request<AfsPage>(`${BUYER}?page=${page}&size=20${orderNo ? `&orderNo=${encodeURIComponent(orderNo)}` : ""}`),
  detail: (no: string) => request<AfsDetail>(`${BUYER}/${encodeURIComponent(no)}`),
  cancel: (no: string) =>
    request<AfsResult>(`${BUYER}/${encodeURIComponent(no)}/cancel`, { method: "POST", body: {}, idempotencyKey: newIdempotencyKey() }),
  label: (no: string) => request<AfsLabel | null>(`${BUYER}/${encodeURIComponent(no)}/return-label`),
  submitTracking: (no: string, carrierCode: string, trackingNo: string) =>
    request<AfsResult>(`${BUYER}/${encodeURIComponent(no)}/return-shipment`, {
      method: "POST",
      body: { requestId: newIdempotencyKey(), carrierCode, trackingNo },
    }),
  escalate: (no: string, reason: string) =>
    request<{ caseNo?: string }>(`${BUYER}/${encodeURIComponent(no)}/escalate`, {
      method: "POST",
      body: { reason },
      idempotencyKey: newIdempotencyKey(),
    }),
  /** 退回发件人（地址原因）后选择：改地址免费重发（addressId 取自地址簿）或退款（变更 iteration-4 #382）。 */
  redelivery: (no: string, reship: boolean, addressId?: string) =>
    request<AfsResult>(`${BUYER}/${encodeURIComponent(no)}/redelivery`, {
      method: "POST",
      body: { reship, addressId },
      idempotencyKey: newIdempotencyKey(),
    }),
  /** 凭证上传：先签发预签名 PUT，再由浏览器直传对象存储，申请时提交 fileKey。 */
  upload: async (file: File): Promise<string> => {
    const put = await request<{ fileKey?: string; uploadUrl?: string }>(`${BUYER}/evidence-uploads`, {
      method: "POST",
      body: { contentType: file.type, contentLength: file.size },
    });
    const res = await fetch(put.uploadUrl ?? "", { method: "PUT", body: file, headers: { "Content-Type": file.type } });
    if (!res.ok) throw new UploadError();
    return put.fileKey ?? "";
  },
};

/** 售后状态、类型、退回方式与进度的买家文案在 lib.aftersale.{status|type|returnMethod|progress}.{码}。 */



/** 进度时间线的步骤（买家端 #14：已批准 → 待寄回 → 运输中 → 已到仓 → 已退款）。 */
export const PROGRESS = ["approved", "shipBack", "inTransit", "received", "refunded"] as const;

export function progressIndex(status: string | undefined, signedAt?: string | null): number {
  switch (status) {
    case "WAIT_BUYER_RETURN":
      return 1;
    case "WAIT_SELLER_RECEIVE":
      return signedAt ? 3 : 2;
    case "REFUNDING":
      return 3;
    case "REFUNDED":
      return 4;
    default:
      return 0;
  }
}

/** 按件估算可退金额（向下取整到分；剩余全部件数时取行可退余额，与后端 RefundCalculator 同口径，最终以后端为准）。 */
export function estimateRefund(maxRefundable: string | undefined, maxQuantity: string | undefined, quantity: number): string {
  const max = Number(maxRefundable ?? "0");
  const all = Number(maxQuantity ?? "0");
  if (!all || quantity >= all) return max.toFixed(2);
  const cents = Math.floor((Math.round(max * 100) * quantity) / all);
  return (cents / 100).toFixed(2);
}

/** 付款后取消：冷静期内一键取消（deadline 在未来，或后端未给截止时间），之后为申请取消。 */
export function cancelLabel(deadline: string | undefined | null, t: Translator<"lib.aftersale">, now = Date.now()): string {
  return isInstantCancel(deadline, now) ? t("cancelOrder") : t("requestCancellation");
}

/** 冷静期内（一键取消）：deadline 在未来，或后端未给截止时间。 */
export function isInstantCancel(deadline: string | undefined | null, now = Date.now()): boolean {
  return !deadline || new Date(deadline).getTime() > now;
}
