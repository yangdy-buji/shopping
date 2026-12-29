import { t } from "./i18n";

/** 状态、类型等代码的显示文案；没登记的原样显示。 */
export type Labels = Record<string, string>;
export const label = (map: Labels, code?: string | null): string => (code ? (map[code] ?? code) : "—");

export const ROLE: Labels = { OWNER: t("店长"), PRODUCT: t("商品运营"), SERVICE: t("客服"), WAREHOUSE: t("仓库") };
export const STAFF_STATUS: Labels = { INVITED: t("待首次登录"), ACTIVE: t("正常"), DISABLED: t("已停用") };
export const APPLICATION_STATUS: Labels = { SUBMITTED: t("审核中"), APPROVED: t("已通过"), REJECTED: t("已退回") };

export const OFFER_STATUS: Labels = { DRAFT: t("草稿"), ON_SHELF: t("在售"), OFF_SHELF: t("已下架"), BANNED: t("平台禁售") };
export const REVIEW_STATUS: Labels = { PENDING: t("待审核"), APPROVED: t("已通过"), REJECTED: t("已退回") };
export const SUBMISSION_STATUS: Labels = { PENDING: t("待审核"), APPROVED: t("已通过"), REJECTED: t("已退回"), WITHDRAWN: t("已撤回") };
export const SUBMISSION_TYPE: Labels = { NEW_PRODUCT: t("新产品"), EDIT_SUGGESTION: t("修改资料") };
export const PRICE_HIT: Labels = {
  BELOW_MIN: t("低于平台允许的最低价"),
  ABOVE_MAX: t("高于平台允许的最高价"),
  DROP_OVER_LIMIT: t("降价幅度较大"),
  RISE_OVER_LIMIT: t("涨价幅度较大"),
  BELOW_COST: t("低于成本价"),
  MARGIN_TOO_LOW: t("毛利过低"),
};

export const ORDER_STATUS: Labels = { WAIT_PAY: t("待付款"), WAIT_SHIP: t("待发货"), SHIPPED: t("已发货"), COMPLETED: t("已完成"), CLOSED: t("已关闭") };
export const DELIVERY_STATUS: Labels = {
  PENDING_SELLER_SHIP: t("待发货"),
  PARTIALLY_SHIPPED: t("部分发货"),
  SHIPPED: t("已发货"),
  DELIVERED: t("已送达"),
  INTERCEPTED: t("已拦截"),
  CANCELLED: t("已取消"),
};
export const TRACK_STATUS: Labels = {
  PRE_TRANSIT: t("待揽收"),
  PICKED_UP: t("已揽收"),
  IN_TRANSIT: t("运输中"),
  OUT_FOR_DELIVERY: t("派送中"),
  DELIVERED: t("已送达"),
  EXCEPTION: t("物流异常"),
  RETURN_TO_SENDER: t("退回发件人"),
};

export const AFTERSALE_STATUS: Labels = {
  INTERCEPTING: t("拦截中"),
  WAIT_SELLER_AUDIT: t("待处理"),
  WAIT_BUYER_RETURN: t("待买家寄回"),
  WAIT_SELLER_RECEIVE: t("待验收"),
  REJECTED: t("已拒绝"),
  INTERVENING: t("平台介入中"),
  REFUNDING: t("退款中"),
  REFUNDED: t("已退款"),
  RESHIPPING: t("补发中"),
  RESHIPPED: t("已补发"),
  CLOSED: t("已关闭"),
};
export const AFTERSALE_TYPE: Labels = {
  REFUND_ONLY_UNSHIPPED: t("仅退款（未发货）"),
  REFUND_ONLY_SHIPPED: t("仅退款（已发货）"),
  RETURN_REFUND: t("退货退款"),
  RESHIP: t("补发"),
};
export const AFTERSALE_REASON: Labels = {
  NO_LONGER_NEEDED: t("不再需要"),
  ORDERED_BY_MISTAKE: t("误购"),
  BETTER_PRICE: t("找到更低价"),
  ARRIVED_LATE: t("送达太晚"),
  DEFECTIVE: t("质量问题或无法使用"),
  DAMAGED_IN_SHIPPING: t("运输破损"),
  NOT_AS_DESCRIBED: t("与描述不符"),
  WRONG_ITEM: t("发错货"),
  MISSING_ITEM: t("少件或缺配件"),
  NOT_RECEIVED: t("未收到货"),
  PACKAGE_LOST: t("包裹丢失"),
  CHANGED_MIND: t("不想要了"),
  BUYER_CANCEL: t("买家取消订单"),
  OPS_CANCEL: t("平台取消订单"),
  SHIPMENT_DELAY: t("无法按时发货"),
  OUT_OF_STOCK: t("缺货"),
  RETURN_TO_SENDER: t("退回发件人"),
  PRODUCT_RECALL: t("产品召回"),
  OTHER: t("其他"),
};
export const AFTERSALE_ACTOR: Labels = { BUYER: t("买家"), SELLER: t("商家"), PLATFORM: t("平台"), SYSTEM: t("系统") };
export const AFTERSALE_ACTION: Labels = {
  APPLY: t("提交申请"),
  MODIFY: t("修改申请"),
  CANCEL: t("撤销申请"),
  APPROVE: t("同意"),
  REJECT: t("拒绝"),
  NEGOTIATE: t("留言"),
  SUBMIT_RETURN: t("填写退货物流"),
  RETURN_SCANNED: t("退货包裹已揽收"),
  RETURN_SIGNED: t("退货已签收"),
  INSPECT: t("验收"),
  APPLY_INTERVENE: t("申请平台介入"),
  ARBITRATE: t("平台判定"),
  INTERCEPT_OK: t("拦截成功"),
  INTERCEPT_FAILED: t("拦截失败"),
  REFUND_REQUESTED: t("发起退款"),
  REFUND_SUCCEEDED: t("已退款"),
  REFUND_FAILED: t("退款失败"),
  TIMEOUT: t("超时自动处理"),
  CLOSE: t("关闭"),
};
export const RETURN_METHOD: Labels = {
  PREPAID_LABEL: t("平台付费的退货面单"),
  QR_CODE: t("二维码退货"),
  BUYER_SELF: t("买家自行寄回"),
  RETURNLESS: t("不用寄回"),
};
export const INSPECT_RESULT: Labels = {
  RESELLABLE: t("完好，可再次销售"),
  OPEN_BOX: t("已拆封"),
  DEFECTIVE: t("有质量问题"),
  UNSALEABLE: t("不能再卖"),
  MISMATCH: t("寄回的不是原物"),
};

export const ENTRY_TYPE: Labels = {
  SALE: t("销售"),
  REFUND: t("退款"),
  DEDUCTION: t("退款扣减"),
  FEE: t("费用"),
  COMPENSATION: t("赔付"),
  DISPUTE: t("拒付"),
  ADJUSTMENT: t("调账"),
};
export const ENTRY_STATUS: Labels = { PENDING: t("待结算"), HELD: t("暂停结算"), DUE: t("待出账"), BILLED: t("已出账"), SETTLED: t("已付款") };
export const BILL_STATUS: Labels = { CREATED: t("待付款"), PAYING: t("付款中"), PAID: t("已付款"), VOID: t("已作废") };
export const HOLD_TYPE: Labels = { AFTERSALE: t("售后处理中"), DISPUTE: t("拒付处理中") };
