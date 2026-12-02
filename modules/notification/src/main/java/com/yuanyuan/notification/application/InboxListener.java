package com.yuanyuan.notification.application;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.event.NoLockRetry;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.aftersale.AftersaleChoiceRequired;
import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.aftersale.AftersaleStatusChanged;
import com.yuanyuan.events.cs.CaseReplied;
import com.yuanyuan.events.cs.CompensationApproved;
import com.yuanyuan.events.fulfillment.LogisticsException;
import com.yuanyuan.events.fulfillment.OrderDelivered;
import com.yuanyuan.events.fulfillment.PackageShipped;
import com.yuanyuan.events.fulfillment.TrackingNotActivated;
import com.yuanyuan.events.promotion.CouponExpiring;
import com.yuanyuan.events.promotion.CouponIssued;
import com.yuanyuan.events.trade.OrderClosed;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.events.user.StockAlertTriggered;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;

/**
 * 站内信（通知与统计 §2 映射表的“站内信”列；一期收尾 A3，变更 iteration-4 #312）：订单（确认、关闭、发货、签收）、售后（状态、退款）、
 * 券到期、客服回复、赔付券退款补发（切片 D2）、赔付通过（变更 iteration-5 #182）。映射以 event_template_mapping 为准（渠道含 INBOX 才发）；经 sendNow(channel = INBOX) 写入，按 requestId 幂等。
 * 与邮件监听器相互独立（邮件仍由各 *MailListener 发送）。站内信只给买家，不需要收件地址。
 */
@Component
@NoLockRetry
class InboxListener {

    private static final Logger log = LoggerFactory.getLogger(InboxListener.class);
    private static final DateTimeFormatter DATE =
            DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US).withZone(SiteContext.businessZone());

    private final EventTemplateMappingMapper mappings;
    private final NotificationSendApi sender;

    InboxListener(EventTemplateMappingMapper mappings, NotificationSendApi sender) {
        this.mappings = mappings;
        this.sender = sender;
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(OrderPaid e) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("orderNo", e.bizNo());
        v.put("link", "/orders/" + e.bizNo());
        send("OrderPaid", "ORDER_CONFIRMED", "INBOX:ORDER_CONFIRMED:" + e.bizNo(), e.userId(), v);
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(OrderClosed e) {
        if (e.userId() <= 0) {
            return;
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("parentOrderNo", e.parentOrderNo());
        v.put("reasonText", closeReason(e.reason(), e.wasPaid()));
        v.put("link", "/orders");
        send("OrderClosed", "ORDER_CLOSED", "INBOX:ORDER_CLOSED:" + e.eventId(), e.userId(), v);
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(PackageShipped e) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("orderNo", e.orderNo());
        v.put("carrierLine", e.carrierCode() == null || e.carrierCode().isBlank() ? "" : " with " + e.carrierCode());
        v.put("link", "/orders/" + e.orderNo());
        send("PackageShipped", "ORDER_SHIPPED", "INBOX:ORDER_SHIPPED:" + e.packageNo(), e.buyerId(), v);
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(OrderDelivered e) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("orderNo", e.orderNo());
        v.put("link", "/orders/" + e.orderNo());
        send("OrderDelivered", "ORDER_DELIVERED", "INBOX:ORDER_DELIVERED:" + e.orderNo(), e.buyerId(), v);
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(AftersaleStatusChanged e) {
        String text = aftersaleStatus(e.to());
        if (text == null || awaitsBuyerChoice(e)) {
            return;
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("aftersaleNo", e.aftersaleNo());
        v.put("orderNo", e.orderNo());
        v.put("statusText", text);
        v.put("link", "/returns/" + e.aftersaleNo());
        send(
                "AftersaleStatusChanged",
                "AFTERSALE_UPDATE",
                "INBOX:AFTERSALE_UPDATE:" + e.aftersaleNo() + ":" + e.to(),
                e.userId(),
                v);
    }

    /** 丢件、退回发件人的系统单不是“审核中”，是等买家选择（变更 iteration-5 #321）：站内信由 AftersaleChoiceRequired 发。 */
    static boolean awaitsBuyerChoice(AftersaleStatusChanged e) {
        return "WAIT_SELLER_AUDIT".equals(e.to())
                && ("PACKAGE_LOST".equals(e.systemTrigger()) || "RETURN_TO_SENDER".equals(e.systemTrigger()));
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(AftersaleChoiceRequired e) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("orderNo", e.orderNo());
        v.put("aftersaleNo", e.aftersaleNo());
        v.put("link", "/returns/" + e.aftersaleNo());
        if ("LOST_CHOICE".equals(e.choiceNode())) {
            v.put("choiceDeadline", e.deadlineAt() == null ? "the deadline" : DATE.format(e.deadlineAt()));
            send(
                    "AftersaleChoiceRequired",
                    AftersaleMailListener.PACKAGE_LOST_CHOICE,
                    "INBOX:" + AftersaleMailListener.PACKAGE_LOST_CHOICE + ":" + e.aftersaleNo(),
                    e.userId(),
                    v);
        } else {
            v.put("statusText", "waiting for your choice");
            send(
                    "AftersaleStatusChanged",
                    "AFTERSALE_UPDATE",
                    "INBOX:AFTERSALE_UPDATE:" + e.aftersaleNo() + ":CHOICE",
                    e.userId(),
                    v);
        }
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(LogisticsException e) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("orderNo", e.orderNo());
        v.put("link", "/orders/" + e.orderNo());
        send("LogisticsException", "LOGISTICS_ISSUE", "INBOX:LOGISTICS_ISSUE:" + e.packageNo(), e.buyerId(), v);
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(TrackingNotActivated e) {
        if (!LogisticsMailListener.SUSPECTED_FAKE.equals(e.stage())) {
            return;
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("orderNo", e.orderNo());
        v.put("link", "/orders/" + e.orderNo() + "/not-received");
        send(
                "TrackingNotActivated",
                LogisticsMailListener.TRACKING_NOT_ACTIVATED,
                "INBOX:TRACKING_NOT_ACTIVATED:" + e.deliveryNo(),
                e.buyerId(),
                v);
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(AftersaleRefunded e) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("orderNo", e.orderNo());
        v.put("refundAmount", money(e.refundTotal()));
        v.put("link", "/returns/" + e.aftersaleNo());
        send(
                "AftersaleRefunded",
                "REFUND_ISSUED",
                "INBOX:REFUND_ISSUED:" + AftersaleMailListener.refundKey(e),
                e.userId(),
                v);
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(CouponExpiring e) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("couponName", e.name() == null || e.name().isBlank() ? "Your coupon" : e.name());
        v.put("validTo", e.validTo() == null ? "" : DATE.format(e.validTo()));
        v.put("link", "/account/coupons");
        send("CouponExpiring", "COUPON_NOTICE", "INBOX:COUPON_NOTICE:" + e.couponId(), e.buyerId(), v);
    }

    /** 赔付券退款补发（切片 D2，变更 iteration-4 #407）：只处理 reason = REFUND_REISSUE，其他发券不发站内信（原有行为不变）。 */
    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(CouponIssued e) {
        if (!CouponIssued.REFUND_REISSUE.equals(e.reason())) {
            return;
        }
        Map<String, String> v = CouponMailListener.variables(e);
        v.put("link", "/account/coupons");
        send(
                "CouponIssued",
                CouponMailListener.TEMPLATE,
                "INBOX:" + CouponMailListener.TEMPLATE + ":" + e.couponId(),
                e.buyerId(),
                v);
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(CompensationApproved e) {
        String template = CompensationMailListener.template(e);
        Map<String, String> v = CompensationMailListener.variables(e);
        if (CompensationMailListener.COUPON_TEMPLATE.equals(template)) {
            v.put("link", "/account/coupons");
        }
        send("CompensationApproved", template, "INBOX:" + template + ":" + e.compensationNo(), e.userId(), v);
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(CaseReplied e) {
        if (!"BUYER".equals(e.requesterType()) || e.requesterId() <= 0 || "CHAT".equals(e.channel())) {
            return;
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("caseNo", e.caseNo());
        v.put("link", "/account/cases/" + e.caseNo());
        send("CaseReplied", "CS_CASE_REPLIED", "INBOX:CS_CASE_REPLIED:" + e.caseEventId(), e.requesterId(), v);
    }

    /** 到货提醒（买家端 #23，切片 U1）：受站内营销提醒偏好约束。 */
    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(StockAlertTriggered e) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("productTitle", e.productTitle());
        v.put("link", e.productUrl());
        send(
                "StockAlertTriggered",
                "BACK_IN_STOCK",
                "INBOX:BACK_IN_STOCK:" + e.alertId() + ":" + e.cycle(),
                e.buyerId(),
                v);
    }

    private void send(String eventType, String template, String requestId, long buyerId, Map<String, String> v) {
        if (buyerId <= 0 || mappings.inboxEnabled(eventType, "BUYER", template) == 0) {
            return;
        }
        NotificationSendApi.SendResult r = sender.sendForEvent(
                new NotificationSendApi.SendNowCommand(requestId, template, "INBOX", "BUYER", buyerId, null, v));
        if ("FAILED".equals(r.status())) {
            log.warn("inbox message failed: template={} messageNo={}", template, r.messageNo());
        }
    }

    static String closeReason(String reason, boolean wasPaid) {
        if (wasPaid) {
            return "it was canceled and refunded.";
        }
        return "PAY_TIMEOUT".equals(reason) ? "payment was not completed in time." : "it was canceled before payment.";
    }

    /** 只对买家有意义的节点发站内信；其他内部状态（INTERCEPTING 等）不发。 */
    static String aftersaleStatus(String to) {
        if (to == null) {
            return null;
        }
        return switch (to) {
            case "WAIT_SELLER_AUDIT" -> "under review";
            case "WAIT_BUYER_RETURN" -> "approved — please send the item back";
            case "WAIT_SELLER_RECEIVE" -> "return on its way to us";
            case "REJECTED" -> "not approved";
            case "REFUNDING" -> "refund in progress";
            case "RESHIPPING" -> "replacement on its way";
            case "CLOSED" -> "closed";
            default -> null;
        };
    }

    static String date(java.time.Instant at) {
        return DATE.format(at);
    }

    static String money(Money m) {
        return m == null
                ? ""
                : "$" + m.amount().setScale(2, java.math.RoundingMode.HALF_UP).toPlainString();
    }
}
