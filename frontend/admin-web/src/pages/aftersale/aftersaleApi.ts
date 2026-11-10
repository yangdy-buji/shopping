import { newIdempotencyKey, request, type AdminComponents } from "@yuanyuan/api-client";
import { t } from "../../i18n";

type S = AdminComponents["schemas"];
export type AfsSummary = S["AfsSummary"];
export type AfsPage = S["AfsPage"];
export type AfsDetail = S["AfsDetail"];
export type AfsPreview = S["AfsPreview"];
export type AfsResult = S["AfsResult"];
export type AfsTimeoutConfig = S["AfsTimeoutConfig"];
export type AfsRefundRisk = S["AfsRefundRisk"];
export type AfsMoney = S["AfsMoney"];
export type AfsForceRefundReview = S["AfsForceRefundReview"];

const base = "/api/admin/v1/aftersales";

export interface ItemAmountInput {
  itemId: string;
  amount: string;
}

const money = (amount: string): AfsMoney => ({ amount, currency: "USD" });

/** 售后异常队列接口（员工以自营商家视角；写操作带 Idempotency-Key）。 */
export const aftersaleAdminApi = {
  list: (queue: string, keyword: string | undefined, page: number) =>
    request<AfsPage>(
      `${base}?queue=${encodeURIComponent(queue)}&page=${page}&size=20${keyword ? `&keyword=${encodeURIComponent(keyword)}` : ""}`,
    ),
  detail: (no: string) => request<AfsDetail>(`${base}/${encodeURIComponent(no)}`),
  preview: (no: string, items: ItemAmountInput[], freight?: string) =>
    request<AfsPreview>(`${base}/${encodeURIComponent(no)}/refund-preview`, {
      method: "POST",
      body: {
        approvedItems: items.map((i) => ({ itemId: i.itemId, amount: money(i.amount) })),
        refundFreight: freight ? money(freight) : undefined,
      },
    }),
  approve: (no: string, body: { items: ItemAmountInput[]; freight?: string; returnMethod?: string; reshipWithReturn?: boolean }) =>
    request<AfsResult>(`${base}/${encodeURIComponent(no)}/approve`, {
      method: "POST",
      idempotencyKey: newIdempotencyKey(),
      body: {
        approvedItems: body.items.length ? body.items.map((i) => ({ itemId: i.itemId, amount: money(i.amount) })) : undefined,
        refundFreight: body.freight ? money(body.freight) : undefined,
        returnMethod: body.returnMethod,
        reshipWithReturn: body.reshipWithReturn,
      },
    }),
  reject: (no: string, reason: string) =>
    request<AfsResult>(`${base}/${encodeURIComponent(no)}/reject`, { method: "POST", idempotencyKey: newIdempotencyKey(), body: { reason } }),
  negotiate: (no: string, message: string, internalNote: boolean, proposed?: string) =>
    request<AfsResult>(`${base}/${encodeURIComponent(no)}/negotiate`, {
      method: "POST",
      idempotencyKey: newIdempotencyKey(),
      body: { message, internalNote, proposedAmount: proposed ? money(proposed) : undefined },
    }),
  inspect: (
    no: string,
    body: { result: string; remark?: string; restockItemIds: string[]; giftReturned: Record<string, boolean>; lowered: ItemAmountInput[] },
  ) =>
    request<AfsResult>(`${base}/${encodeURIComponent(no)}/inspect`, {
      method: "POST",
      idempotencyKey: newIdempotencyKey(),
      body: {
        result: body.result,
        remark: body.remark,
        restockItemIds: body.restockItemIds,
        giftReturned: body.giftReturned,
        inspectedAmounts: Object.fromEntries(body.lowered.map((l) => [l.itemId, money(l.amount)])),
      },
    }),
  redoService: (no: string, reason: string) =>
    request<AfsResult>(`${base}/${encodeURIComponent(no)}/redo-service`, {
      method: "POST",
      idempotencyKey: newIdempotencyKey(),
      body: { reason },
    }),
  retryRefund: (no: string) => request<AfsResult>(`${base}/${encodeURIComponent(no)}/retry-refund`, { method: "POST" }),
  onBehalf: (body: { orderNo: string; type: string; items: { itemId: string; quantity: string }[]; reasonCode: string; description?: string; caseNo?: string; force?: boolean }) =>
    request<AfsResult>(`${base}/on-behalf`, { method: "POST", idempotencyKey: newIdempotencyKey(), body }),
  sellerRefund: (body: { orderNo: string; items: { itemId: string; quantity: string }[]; reasonCode: string; description?: string }) =>
    request<AfsResult>(`${base}/seller-refunds`, { method: "POST", idempotencyKey: newIdempotencyKey(), body }),
  /** 强制退款复核记录（迭代 4 #123；status 缺省 PENDING）。 */
  forceRefundReviews: (status = "PENDING") =>
    request<AfsForceRefundReview[]>(`${base}/force-refund-reviews?status=${encodeURIComponent(status)}`),
  /** 复核强制退款：复核人须不同于发起人（后端判定，403 AFTERSALE_SELF_REVIEW）。 */
  reviewForceRefund: (reviewNo: string, approved: boolean, remark?: string) =>
    request<AfsResult>(`${base}/force-refund-reviews/${encodeURIComponent(reviewNo)}/review`, { method: "POST", body: { approved, remark } }),
  timeoutConfigs: () => request<AfsTimeoutConfig[]>(`${base}/timeout-configs`),
  refundRisk: (buyerId: string) => request<AfsRefundRisk>(`${base}/buyers/${encodeURIComponent(buyerId)}/refund-risk`),
  setRefundAbuse: (buyerId: string, status: string, reason: string) =>
    request<AfsRefundRisk>(`${base}/buyers/${encodeURIComponent(buyerId)}/refund-abuse`, {
      method: "POST",
      idempotencyKey: newIdempotencyKey(),
      body: { status, reason },
    }),
};

export const QUEUES: [string, string][] = [
  ["POLICY_REVIEW", t("政策外待审核")],
  ["NOT_RECEIVED_REVIEW", t("未收到货")],
  ["WAIT_INSPECT", t("待验收")],
  ["RESHIP", t("补发")],
  ["INTERCEPT_FAILED", t("拦截失败")],
  ["REFUND_FAILED", t("退款失败")],
  ["ALL", t("全部")],
];

export const AFS_STATUS: Record<string, { label: string; color: string }> = {
  INTERCEPTING: { label: t("拦截中"), color: "orange" },
  WAIT_SELLER_AUDIT: { label: t("待审核"), color: "gold" },
  WAIT_BUYER_RETURN: { label: t("待买家退货"), color: "blue" },
  WAIT_SELLER_RECEIVE: { label: t("待验收"), color: "cyan" },
  REJECTED: { label: t("已拒绝"), color: "red" },
  REFUNDING: { label: t("退款中"), color: "purple" },
  REFUNDED: { label: t("退款成功"), color: "green" },
  RESHIPPING: { label: t("补发中"), color: "geekblue" },
  RESHIPPED: { label: t("已补发"), color: "green" },
  CLOSED: { label: t("已关闭"), color: "default" },
};

export const AFS_TYPE: Record<string, string> = {
  REFUND_ONLY_UNSHIPPED: t("仅退款（未发货）"),
  REFUND_ONLY_SHIPPED: t("仅退款（已发货）"),
  RETURN_REFUND: t("退货退款"),
  RESHIP: t("补发"),
};

export const INSPECT_RESULTS: [string, string][] = [
  ["RESELLABLE", t("全新可二次销售")],
  ["OPEN_BOX", t("已拆封完好")],
  ["DEFECTIVE", t("有缺陷")],
  ["UNSALEABLE", t("不可销售")],
  ["MISMATCH", t("非原物或空包")],
];

export const FORCE_REVIEW_STATUS: Record<string, { label: string; color: string }> = {
  PENDING: { label: t("待复核"), color: "gold" },
  APPROVED: { label: t("已通过"), color: "green" },
  REJECTED: { label: t("已驳回"), color: "red" },
  AUTO_APPROVED: { label: t("未超阈值自动执行"), color: "default" },
};

export function fmt(m?: { amount?: string } | null) {
  return m?.amount ? `$${m.amount}` : "—";
}

/** "itemId:数量" 逐行解析（代客创建与卖家主动退款的行输入）。 */
export function parseItems(text: string): { itemId: string; quantity: string }[] {
  return text
    .split(/[\n,]/)
    .map((s) => s.trim())
    .filter(Boolean)
    .map((s) => {
      const [itemId, quantity] = s.split(":").map((p) => p.trim());
      return { itemId, quantity: quantity || "1" };
    });
}
