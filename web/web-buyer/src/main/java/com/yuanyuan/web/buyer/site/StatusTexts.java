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
}
