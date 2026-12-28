package com.yuanyuan.notification.application;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * 通知变量里由代码生成的文字（状态说明、关闭原因、日期、金额），按站点语言给出（cn-#57）：美国站英文，中国站中文。
 * 与模板语言同一口径：站点语言是部署固定的（{@link NotificationSendService#siteLocale()}），模板没有该语言的版本时回退 en-US，
 * 这里的文字也只在中国站给中文。金额按金额自己的币种加符号（USD $、CNY ¥，其他前置币种代码），保留两位小数。
 */
final class NoticeText {

    private static final DateTimeFormatter EN_DATE = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US);
    private static final DateTimeFormatter ZH_DATE = DateTimeFormatter.ofPattern("yyyy年M月d日", Locale.CHINA);

    private static final DateTimeFormatter EN_DATE_TIME = DateTimeFormatter.ofPattern("MMM d, yyyy, h:mm a", Locale.US);
    private static final DateTimeFormatter ZH_DATE_TIME = DateTimeFormatter.ofPattern("yyyy年M月d日 HH:mm", Locale.CHINA);

    private NoticeText() {}

    static boolean zh() {
        return SiteContext.chinaSite();
    }

    static String money(Money m) {
        if (m == null) {
            return "";
        }
        String code = m.currency().getCurrencyCode();
        String symbol = switch (code) {
            case "USD" -> "$";
            case "CNY" -> "¥";
            default -> code + " ";
        };
        return symbol + m.amount().setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    /** 业务日时区的日期：英文 “Dec 8, 2026”，中文 “2026年12月8日”。 */
    static String date(Instant at) {
        return date(zh(), at);
    }

    static String date(boolean zh, Instant at) {
        return (zh ? ZH_DATE : EN_DATE).withZone(SiteContext.businessZone()).format(at);
    }

    /** 业务日时区的日期与时刻：英文 “Dec 8, 2026, 6:00 PM”，中文 “2026年12月8日 18:00”。 */
    static String dateTime(Instant at) {
        return dateTime(zh(), at);
    }

    static String dateTime(boolean zh, Instant at) {
        return (zh ? ZH_DATE_TIME : EN_DATE_TIME)
                .withZone(SiteContext.businessZone())
                .format(at);
    }

    /** 门店自提交货时登记的包裹（没有承运商与运单号，cn-#144）。 */
    static boolean pickup(com.yuanyuan.events.fulfillment.PackageShipped e) {
        return "PICKUP".equals(e.serviceLevel());
    }

    static String closeReason(String reason, boolean wasPaid) {
        return closeReason(zh(), reason, wasPaid);
    }

    static String closeReason(boolean zh, String reason, boolean wasPaid) {
        if (wasPaid) {
            return zh ? "订单已取消，款项已原路退回。" : "it was canceled and refunded.";
        }
        if ("PAY_TIMEOUT".equals(reason)) {
            return zh ? "订单超时未支付。" : "payment was not completed in time.";
        }
        return zh ? "订单在支付前已取消。" : "it was canceled before payment.";
    }

    /** 只对买家有意义的售后节点有说明；其他内部状态（INTERCEPTING 等）为 null，不发站内信。 */
    static String aftersaleStatus(String to) {
        return aftersaleStatus(zh(), to);
    }

    static String aftersaleStatus(boolean zh, String to) {
        if (to == null) {
            return null;
        }
        return switch (to) {
            case "WAIT_SELLER_AUDIT" -> zh ? "审核中" : "under review";
            case "WAIT_BUYER_RETURN" -> zh ? "已同意，请寄回商品" : "approved — please send the item back";
            case "WAIT_SELLER_RECEIVE" -> zh ? "退货寄回中" : "return on its way to us";
            case "REJECTED" -> zh ? "未通过" : "not approved";
            case "REFUNDING" -> zh ? "退款处理中" : "refund in progress";
            case "RESHIPPING" -> zh ? "补发商品已寄出" : "replacement on its way";
            case "CLOSED" -> zh ? "已关闭" : "closed";
            default -> null;
        };
    }

    static String awaitingChoice() {
        return zh() ? "等待您选择处理方式" : "waiting for your choice";
    }

    /** 中国站常用承运商的中文名（与 carrier 字典的中国站条目一致，cn-#76）；不在表里的显示编码。 */
    private static final java.util.Map<String, String> CARRIERS_CN = java.util.Map.of(
            "SF", "顺丰速运",
            "ZTO", "中通快递",
            "YTO", "圆通速递",
            "JD", "京东快递",
            "YD", "韵达快递",
            "STO", "申通快递",
            "YZPY", "邮政快递包裹",
            "JTSD", "极兔速递");

    /** 发货站内信的承运商短语：英文 “ with UPS”，中文 “（顺丰速运）”；没有承运商为空。 */
    static String carrierLine(String carrierCode) {
        return carrierLine(zh(), carrierCode);
    }

    static String carrierLine(boolean zh, String carrierCode) {
        if (carrierCode == null || carrierCode.isBlank()) {
            return "";
        }
        return zh ? "（" + CARRIERS_CN.getOrDefault(carrierCode, carrierCode) + "）" : " with " + carrierCode;
    }

    static String deadlineFallback() {
        return zh() ? "截止时间" : "the deadline";
    }

    static String couponName(String name) {
        return name == null || name.isBlank() ? (zh() ? "您的优惠券" : "Your coupon") : name;
    }

    static String recallTitle(String title) {
        return title == null ? (zh() ? "商品安全召回" : "Product safety recall") : title;
    }

    static String remedy(String remedy) {
        return remedy(zh(), remedy);
    }

    static String remedy(boolean zh, String remedy) {
        if (remedy == null) {
            return zh ? "退款" : "a refund";
        }
        return switch (remedy) {
            case "REPLACE" -> zh ? "免费换新" : "a free replacement";
            case "REPAIR" -> zh ? "免费维修" : "a free repair";
            default -> zh ? "全额退款" : "a full refund";
        };
    }
}
