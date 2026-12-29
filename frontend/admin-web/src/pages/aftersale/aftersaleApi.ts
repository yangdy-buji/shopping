import { moneyText } from "../../site";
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

/** 员工录入的金额 → 金额对象；币种由页面按站点币种给（siteCurrency，中国站人民币）。 */
const money = (amount: string, currency: string): AfsMoney => ({ amount, currency });

/** 售后异常队列接口（自营与第三方商家的单都在这里；写操作带 Idempotency-Key）。 */
export const aftersaleAdminApi = {
  list: (queue: string, keyword: string | undefined, page: number, sellerId?: string) =>
    request<AfsPage>(
      `${base}?queue=${encodeURIComponent(queue)}&page=${page}&size=20${keyword ? `&keyword=${encodeURIComponent(keyword)}` : ""}${sellerId ? `&sellerId=${encodeURIComponent(sellerId)}` : ""}`,
    ),
  detail: (no: string) => request<AfsDetail>(`${base}/${encodeURIComponent(no)}`),
  preview: (no: string, items: ItemAmountInput[], freight: string | undefined, currency: string) =>
    request<AfsPreview>(`${base}/${encodeURIComponent(no)}/refund-preview`, {
      method: "POST",
      body: {
        approvedItems: items.map((i) => ({ itemId: i.itemId, amount: money(i.amount, currency) })),
        refundFreight: freight ? money(freight, currency) : undefined,
      },
    }),
  approve: (no: string, body: { items: ItemAmountInput[]; freight?: string; returnMethod?: string; reshipWithReturn?: boolean; currency: string }) =>
    request<AfsResult>(`${base}/${encodeURIComponent(no)}/approve`, {
      method: "POST",
      idempotencyKey: newIdempotencyKey(),
      body: {
        approvedItems: body.items.length ? body.items.map((i) => ({ itemId: i.itemId, amount: money(i.amount, body.currency) })) : undefined,
        refundFreight: body.freight ? money(body.freight, body.currency) : undefined,
        returnMethod: body.returnMethod,
        reshipWithReturn: body.reshipWithReturn,
      },
    }),
  reject: (no: string, reason: string) =>
    request<AfsResult>(`${base}/${encodeURIComponent(no)}/reject`, { method: "POST", idempotencyKey: newIdempotencyKey(), body: { reason } }),
  negotiate: (no: string, message: string, internalNote: boolean, proposed: string | undefined, currency: string) =>
    request<AfsResult>(`${base}/${encodeURIComponent(no)}/negotiate`, {
      method: "POST",
      idempotencyKey: newIdempotencyKey(),
      body: { message, internalNote, proposedAmount: proposed ? money(proposed, currency) : undefined },
    }),
  inspect: (
    no: string,
    body: { result: string; remark?: string; restockItemIds: string[]; giftReturned: Record<string, boolean>; lowered: ItemAmountInput[]; currency: string },
  ) =>
    request<AfsResult>(`${base}/${encodeURIComponent(no)}/inspect`, {
      method: "POST",
      idempotencyKey: newIdempotencyKey(),
      body: {
        result: body.result,
        remark: body.remark,
        restockItemIds: body.restockItemIds,
        giftReturned: body.giftReturned,
        inspectedAmounts: Object.fromEntries(body.lowered.map((l) => [l.itemId, money(l.amount, body.currency)])),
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

/**
 * 各原因适用的售后类型（与 aftersale_reason.applicable_types 一致，见迁移 V202612084301、V202612223264、V202612224404；后端仍按库里的定义校验）。
 * 代客创建按类型只列适用的原因，避免选了不适用的原因提交后才报错（走查 FC-2，变更 5-#795）。
 */
export const AFS_REASON_TYPES: Record<string, string[]> = {
  NO_LONGER_NEEDED: ["RETURN_REFUND"],
  ORDERED_BY_MISTAKE: ["RETURN_REFUND"],
  BETTER_PRICE: ["RETURN_REFUND"],
  ARRIVED_LATE: ["RETURN_REFUND"],
  DEFECTIVE: ["RETURN_REFUND", "RESHIP", "REFUND_ONLY_SHIPPED"],
  DAMAGED_IN_SHIPPING: ["RETURN_REFUND", "RESHIP"],
  NOT_AS_DESCRIBED: ["RETURN_REFUND"],
  WRONG_ITEM: ["RETURN_REFUND", "RESHIP"],
  MISSING_ITEM: ["REFUND_ONLY_SHIPPED", "RESHIP"],
  NOT_RECEIVED: ["REFUND_ONLY_SHIPPED", "RESHIP"],
  PACKAGE_LOST: ["REFUND_ONLY_SHIPPED", "RESHIP"],
  CHANGED_MIND: ["REFUND_ONLY_UNSHIPPED"],
  BUYER_CANCEL: ["REFUND_ONLY_UNSHIPPED"],
  OPS_CANCEL: ["REFUND_ONLY_UNSHIPPED"],
  EARLY_FRAUD_WARNING: ["REFUND_ONLY_UNSHIPPED"],
  SHIPMENT_DELAY: ["REFUND_ONLY_UNSHIPPED"],
  OUT_OF_STOCK: ["REFUND_ONLY_UNSHIPPED"],
  RETURN_TO_SENDER: ["REFUND_ONLY_SHIPPED"],
  PRODUCT_RECALL: ["REFUND_ONLY_UNSHIPPED", "REFUND_ONLY_SHIPPED", "RESHIP"],
  SERVICE_NOT_NEEDED: ["REFUND_ONLY_UNSHIPPED"],
  SITE_NOT_READY: ["REFUND_ONLY_UNSHIPPED"],
  INSTALL_QUALITY: ["REFUND_ONLY_SHIPPED"],
  SERVICE_UNFULFILLED: ["REFUND_ONLY_UNSHIPPED", "REFUND_ONLY_SHIPPED"],
  UNUSED_VOUCHER: ["REFUND_ONLY_SHIPPED"],
  CODE_NOT_NEEDED: ["REFUND_ONLY_SHIPPED"],
  CODE_INVALID: ["REFUND_ONLY_SHIPPED"],
  VOUCHER_EXPIRED: ["REFUND_ONLY_SHIPPED"],
  PICKUP_EXPIRED: ["REFUND_ONLY_UNSHIPPED"],
  PICKUP_UNAVAILABLE: ["REFUND_ONLY_UNSHIPPED"],
  SHORT_WEIGHT: ["REFUND_ONLY_SHIPPED"],
  OTHER: ["REFUND_ONLY_SHIPPED"],
};

/** 代客创建切换类型时的缺省原因（须适用于该类型）。 */
export const AFS_DEFAULT_REASON: Record<string, string> = {
  REFUND_ONLY_UNSHIPPED: "CHANGED_MIND",
  REFUND_ONLY_SHIPPED: "OTHER",
  RETURN_REFUND: "NO_LONGER_NEEDED",
  RESHIP: "DEFECTIVE",
};

/** 订单已发货（整单 SHIPPED / COMPLETED）：代客创建默认仅退款（已发货），否则默认仅退款（未发货）。 */
export function orderShipped(status?: string): boolean {
  return status === "SHIPPED" || status === "COMPLETED";
}

/** 字典取值（共用 src/dict.ts）：未登记的值原样显示；后台原因等字段走字典（UAT §6.2 第 9 条，变更 iteration-5 #756）。 */
export { label } from "../../dict";

/** 售后原因（aftersale_reason 表的 code；买家端显示英文 name，后台显示中文）。 */
export const AFS_REASON: Record<string, string> = {
  NO_LONGER_NEEDED: t("不再需要"),
  ORDERED_BY_MISTAKE: t("误购"),
  BETTER_PRICE: t("找到更低价"),
  ARRIVED_LATE: t("送达太晚"),
  DEFECTIVE: t("质量问题 / 无法使用"),
  DAMAGED_IN_SHIPPING: t("运输破损"),
  NOT_AS_DESCRIBED: t("与描述不符"),
  WRONG_ITEM: t("发错货"),
  MISSING_ITEM: t("少件 / 缺配件"),
  NOT_RECEIVED: t("未收到货"),
  PACKAGE_LOST: t("包裹丢失"),
  CHANGED_MIND: t("不想要了"),
  BUYER_CANCEL: t("买家取消订单"),
  OPS_CANCEL: t("客服取消订单"),
  EARLY_FRAUD_WARNING: t("发卡行欺诈预警"),
  SHIPMENT_DELAY: t("无法按时发货"),
  OUT_OF_STOCK: t("缺货"),
  RETURN_TO_SENDER: t("包裹退回发件人"),
  PRODUCT_RECALL: t("产品召回"),
  SERVICE_NOT_NEEDED: t("不再需要服务"),
  SITE_NOT_READY: t("现场不具备安装条件"),
  INSTALL_QUALITY: t("安装质量问题"),
  SERVICE_UNFULFILLED: t("服务未能完成"),
  UNUSED_VOUCHER: t("服务券剩余次数不再需要"),
  CODE_NOT_NEEDED: t("兑换码不再需要"),
  CODE_INVALID: t("兑换码无效"),
  VOUCHER_EXPIRED: t("服务券过期未用完"),
  PICKUP_EXPIRED: t("到期未取货"),
  PICKUP_UNAVAILABLE: t("门店无法备货"),
  SHORT_WEIGHT: t("实际偏轻退差价"),
  OTHER: t("其他"),
};

/** 发起方（Initiator）与时间线操作方（ActorType）。 */
export const AFS_ACTOR: Record<string, string> = {
  BUYER: t("买家"),
  SELLER: t("商家"),
  PLATFORM: t("平台"),
  SYSTEM: t("系统"),
};

export const SYSTEM_TRIGGER: Record<string, string> = {
  LINKED_SERVICE: t("关联服务联动"),
  RETURN_TO_SENDER: t("包裹退回发件人"),
  PACKAGE_LOST: t("包裹丢失"),
  SHIPMENT_DELAY: t("发货延迟"),
  PRODUCT_RECALL: t("产品召回"),
  WORK_ORDER_FAILED: t("服务工单失败"),
  SCHEDULE_EXPIRED: t("预约过期"),
  BUYER_CANCEL_IN_COOLING: t("冷静期内买家取消"),
  BUYER_CANCEL_REQUEST: t("买家申请取消"),
  EARLY_FRAUD_WARNING: t("发卡行欺诈预警"),
  VOUCHER_EXPIRED: t("服务券过期自动退"),
  PICKUP_EXPIRED: t("到期未取货"),
  PICKUP_UNAVAILABLE: t("门店无法备货"),
};

export const AFS_REFUND_STATUS: Record<string, string> = {
  PROCESSING: t("退款中"),
  SUCCEEDED: t("已退款"),
  FAILED: t("退款失败"),
  OFFLINE_PENDING: t("线下退款待复核"),
};

export const ITEM_TYPE: Record<string, string> = {
  GOODS: t("商品"),
  GIFT: t("赠品"),
  SERVICE: t("服务"),
};

export const GIFT_HANDLING: Record<string, string> = {
  RETURN: t("随主商品退回"),
  KEEP_DEDUCT: t("保留并扣减"),
};

export const GIFT_RESULT: Record<string, string> = {
  PENDING: t("待处理"),
  RETURNED: t("已退回"),
  DEDUCTED: t("已扣减"),
};

export const RETURN_METHOD: Record<string, string> = {
  PREPAID_LABEL: t("预付面单"),
  QR_CODE: t("二维码退货"),
  BUYER_SELF: t("买家自寄"),
  RETURNLESS: t("无需退回"),
};

export const LABEL_ISSUE: Record<string, string> = {
  RETRYING: t("暂时失败，系统稍后自动重试"),
  FAILED: t("生成失败，已转客服"),
};

export const TRACK_EXCEPTION: Record<string, string> = {
  EXCEPTION: t("承运商异常"),
  RETURN_TO_SENDER: t("退回发件人"),
};

export const RISK_FLAG: Record<string, string> = {
  DEST_MISMATCH: t("退货目的地不符"),
  TRACKING_REUSED: t("运单号重复使用"),
};

/** 时间线动作（AftersaleAction）。 */
export const AFS_ACTION: Record<string, string> = {
  APPLY: t("提交申请"),
  MODIFY: t("修改申请"),
  CANCEL: t("撤销申请"),
  APPROVE: t("同意"),
  REJECT: t("拒绝"),
  NEGOTIATE: t("协商留言"),
  SUBMIT_RETURN: t("填写退货物流"),
  RETURN_SCANNED: t("退货包裹揽收"),
  RETURN_SIGNED: t("退货签收"),
  INSPECT: t("验收"),
  APPLY_INTERVENE: t("申请平台介入"),
  ARBITRATE: t("平台判定"),
  INTERCEPT_OK: t("拦截成功"),
  INTERCEPT_FAILED: t("拦截失败"),
  REFUND_REQUESTED: t("发起退款"),
  REFUND_SUCCEEDED: t("退款成功"),
  REFUND_FAILED: t("退款失败"),
  DISPUTE_HOLD: t("拒付冻结"),
  TIMEOUT: t("超时处理"),
  CLOSE: t("关闭"),
  GIFT_DEDUCTED: t("赠品扣减"),
  SERVICE_HOLD: t("服务暂停"),
  SERVICE_RELEASED: t("服务恢复"),
  SERVICE_CANCELLED: t("服务取消"),
  SERVICE_REDO: t("安排返工"),
  LINKED_REFUND: t("联动退款"),
  RESHIP_APPROVED: t("同意补发"),
  RESHIP_SHIPPED: t("补发已发货"),
  RISK_FLAGGED: t("风控标记"),
  TRANSFERRED_TO_CS: t("转客服"),
  OFFLINE_REFUND: t("线下退款"),
  RETURN_LABEL_FAILED: t("退货面单生成失败"),
  RETURN_EXCEPTION: t("退货包裹轨迹异常"),
  RETURN_OVERDUE: t("退货在途超时"),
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

export const fmt = (m?: { amount?: string; currency?: string } | null) => moneyText(m);
