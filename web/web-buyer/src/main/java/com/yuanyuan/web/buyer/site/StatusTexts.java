package com.yuanyuan.web.buyer.site;

import com.yuanyuan.common.site.SiteContext;

/**
 * 买家接口里随状态码下发的展示文案（小程序审计 S2，cn-#58）。语言跟站点走（与站内信 cn-#57、站点固定语言 cn-#41 同一口径）：
 * 中国站中文，美国站英文；文案与买家站 messages 的同名状态一致。不认识的状态返回 null，客户端按状态码自行兜底。
 */
public final class StatusTexts {

    private StatusTexts() {}

    /** 售后单状态（AftersaleStatus）。 */
    public static String aftersale(String status) {
        return aftersale(SiteContext.chinaSite(), status);
    }

    static String aftersale(boolean zh, String status) {
        if (status == null) {
            return null;
        }
        return switch (status) {
            case "INTERCEPTING" -> zh ? "正在取消订单" : "Canceling your order";
            case "WAIT_SELLER_AUDIT" -> zh ? "审核中" : "Under review";
            case "WAIT_BUYER_RETURN" -> zh ? "已同意 · 请寄回商品" : "Approved · ship your return";
            case "WAIT_SELLER_RECEIVE" -> zh ? "退货寄回中" : "Return on its way";
            case "REJECTED" -> zh ? "未通过" : "Not approved";
            case "INTERVENING" -> zh ? "平台介入处理中" : "Under platform review";
            case "REFUNDING" -> zh ? "退款中" : "Refund in progress";
            case "REFUNDED" -> zh ? "已退款" : "Refunded";
            case "RESHIPPING" -> zh ? "补发中" : "Replacement on the way";
            case "RESHIPPED" -> zh ? "已补发" : "Replacement shipped";
            case "CLOSED" -> zh ? "已关闭" : "Closed";
            default -> null;
        };
    }

    /** 买家券状态（AVAILABLE / LOCKED / USED / EXPIRED / VOIDED）。 */
    public static String coupon(String status) {
        return coupon(SiteContext.chinaSite(), status);
    }

    static String coupon(boolean zh, String status) {
        if (status == null) {
            return null;
        }
        return switch (status) {
            case "AVAILABLE" -> zh ? "可使用" : "Available";
            case "LOCKED" -> zh ? "下单占用中" : "Reserved for an order";
            case "USED" -> zh ? "已使用" : "Used";
            case "EXPIRED" -> zh ? "已过期" : "Expired";
            case "VOIDED" -> zh ? "已作废" : "Voided";
            default -> null;
        };
    }

    /** 订单时间线节点（OrderViews.detail 的固定英文标签）；美国站原样用标签，中国站出中文（cn-#130）。 */
    public static String timeline(String label) {
        return timeline(SiteContext.chinaSite(), label);
    }

    static String timeline(boolean zh, String label) {
        if (label == null || !zh) {
            return label;
        }
        return switch (label) {
            case "Ordered" -> "下单";
            case "Paid" -> "付款";
            case "Shipped" -> "发货";
            case "Picked up" -> "取货";
            case "Not picked up" -> "逾期未取，已结案";
            case "Delivered" -> "签收";
            case "Completed" -> "完成";
            case "Cancellation requested" -> "申请取消";
            case "Canceled" -> "已取消";
            default -> label;
        };
    }

    /** 售后进度时间线的动作（AftersaleAction），文案与买家站 lib.aftersale.action 一致；只供内部看的动作为空（cn-#130）。 */
    public static String aftersaleAction(String action) {
        return aftersaleAction(SiteContext.chinaSite(), action);
    }

    static String aftersaleAction(boolean zh, String action) {
        if (action == null) {
            return null;
        }
        return switch (action) {
            case "APPLY" -> zh ? "已提交申请" : "Request submitted";
            case "MODIFY" -> zh ? "已修改申请" : "Request updated";
            case "CANCEL" -> zh ? "已撤销申请" : "Request canceled";
            case "APPROVE" -> zh ? "申请已通过" : "Request approved";
            case "REJECT" -> zh ? "申请未通过" : "Request not approved";
            case "NEGOTIATE" -> zh ? "卖家留言" : "Message from the seller";
            case "SUBMIT_RETURN" -> zh ? "已填写退货运单号" : "Return tracking added";
            case "RETURN_SCANNED" -> zh ? "退货包裹已揽收" : "Return package picked up by the carrier";
            case "RETURN_SIGNED" -> zh ? "退货包裹已送达仓库" : "Return package arrived at the fulfillment center";
            case "INSPECT" -> zh ? "退货商品已质检" : "Returned item inspected";
            case "APPLY_INTERVENE" -> zh ? "已申请平台介入" : "Review requested";
            case "ARBITRATE" -> zh ? "平台已处理" : "Decision made";
            case "INTERCEPT_OK" -> zh ? "已拦截发货" : "Shipment stopped";
            case "INTERCEPT_FAILED" -> zh ? "部分商品已发出" : "Some items had already shipped";
            case "REFUND_REQUESTED" -> zh ? "已发起退款" : "Refund started";
            case "REFUND_SUCCEEDED" -> zh ? "退款已到账" : "Refund issued";
            case "REFUND_FAILED" -> zh ? "退款延迟，正在重试" : "Refund delayed. We're retrying";
            case "DISPUTE_HOLD" -> zh ? "支付争议处理中，暂缓处理" : "On hold while a payment dispute is reviewed";
            case "TIMEOUT" -> zh ? "系统自动更新" : "Updated automatically";
            case "CLOSE" -> zh ? "申请已关闭" : "Request closed";
            case "GIFT_DEDUCTED" -> zh ? "赠品未退回，已扣除赠品金额" : "Free gift not returned. Its value was deducted";
            case "SERVICE_HOLD" -> zh ? "关联服务已暂停" : "Related service paused";
            case "SERVICE_RELEASED" -> zh ? "关联服务已恢复" : "Related service resumed";
            case "SERVICE_CANCELLED" -> zh ? "关联服务已取消" : "Related service canceled";
            case "SERVICE_REDO" -> zh ? "上门服务已改约" : "Service visit rescheduled";
            case "LINKED_REFUND" -> zh ? "关联服务已退款" : "Related service refunded";
            case "RESHIP_APPROVED" -> zh ? "补发已同意" : "Replacement approved";
            case "RESHIP_SHIPPED" -> zh ? "补发商品已发出" : "Replacement shipped";
            case "TRANSFERRED_TO_CS" -> zh ? "已转客服处理" : "Sent to our support team";
            case "OFFLINE_REFUND" -> zh ? "客服正在为你退款" : "Refund being issued by our support team";
            case "RETURN_LABEL_FAILED" -> zh ? "预付退货运单生成失败" : "We couldn't create a prepaid return label";
            case "RETURN_EXCEPTION" -> zh ? "快递反馈你的退货包裹有异常" : "The carrier reported an issue with your return package";
            case "RETURN_OVERDUE" ->
                zh ? "退货包裹尚未送达，客服正在核查" : "Return package hasn't arrived yet. Our support team is checking";
            default -> null;
        };
    }
}
