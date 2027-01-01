package com.yuanyuan.notification.application;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.event.NoLockRetry;
import com.yuanyuan.events.aftersale.AftersaleChoiceRequired;
import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.aftersale.AftersaleStatusChanged;
import com.yuanyuan.events.cs.CaseReplied;
import com.yuanyuan.events.cs.CompensationApproved;
import com.yuanyuan.events.fulfillment.InstantRiderDelayed;
import com.yuanyuan.events.fulfillment.LogisticsException;
import com.yuanyuan.events.fulfillment.OrderDelivered;
import com.yuanyuan.events.fulfillment.PackageShipped;
import com.yuanyuan.events.fulfillment.PickupExpiring;
import com.yuanyuan.events.fulfillment.PickupOverdue;
import com.yuanyuan.events.fulfillment.PickupReady;
import com.yuanyuan.events.fulfillment.PickupRefundRequired;
import com.yuanyuan.events.fulfillment.TrackingNotActivated;
import com.yuanyuan.events.promotion.CouponExpiring;
import com.yuanyuan.events.promotion.CouponIssued;
import com.yuanyuan.events.trade.OrderClosed;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.events.user.StockAlertTriggered;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper;
import java.util.LinkedHashMap;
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
        if (NoticeText.pickup(e)) {
            return; // 自提：买家当面取走，不发“已发货”（cn-#144）
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("orderNo", e.orderNo());
        v.put("carrierLine", NoticeText.carrierLine(e.carrierCode()));
        v.put("link", "/orders/" + e.orderNo());
        send("PackageShipped", "ORDER_SHIPPED", "INBOX:ORDER_SHIPPED:" + e.packageNo(), e.buyerId(), v);
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(OrderDelivered e) {
        if ("PICKUP".equals(e.shipMode())) {
            return; // 自提：买家当面取走，不发“已签收”（cn-#144）
        }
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

    /** 自提单可以取货（cn-#144）；售后结束后重新起算保留期会再发一次。内容不带取货码。 */
    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(PickupReady e) {
        send(
                "PickupReady",
                "PICKUP_READY",
                "INBOX:PICKUP_READY:" + e.eventId(),
                e.buyerId(),
                pickup(e.orderNo(), e.storeName(), e.holdUntil()));
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(PickupExpiring e) {
        send(
                "PickupExpiring",
                "PICKUP_EXPIRING",
                "INBOX:PICKUP_EXPIRING:" + e.eventId(),
                e.buyerId(),
                pickup(e.orderNo(), e.storeName(), e.holdUntil()));
    }

    /** 过了最晚取货时间：不退款，提醒尽快来取。 */
    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(PickupOverdue e) {
        send(
                "PickupOverdue",
                "PICKUP_EXPIRED",
                "INBOX:PICKUP_EXPIRED:" + e.eventId(),
                e.buyerId(),
                pickup(e.orderNo(), e.storeName(), e.holdUntil()));
    }

    /** 即时配送一直没人接单（cn-#170）；一单只发一次。 */
    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(InstantRiderDelayed e) {
        send(
                "InstantRiderDelayed",
                "INSTANT_RIDER_DELAYED",
                "INBOX:INSTANT_RIDER_DELAYED:" + e.deliveryNo(),
                e.buyerId(),
                pickup(e.orderNo(), e.storeName(), null));
    }

    /** 门店无法备货或送不出去，正在全额退款。 */
    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(PickupRefundRequired e) {
        String template = "PICKUP_UNAVAILABLE";
        send(
                "PickupRefundRequired",
                template,
                "INBOX:" + template + ":" + e.deliveryNo(),
                e.buyerId(),
                pickup(e.orderNo(), null, null));
    }

    private static Map<String, String> pickup(String orderNo, String storeName, java.time.Instant holdUntil) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("orderNo", orderNo);
        if (storeName != null) {
            v.put("storeName", storeName);
        }
        if (holdUntil != null) {
            v.put("holdUntil", NoticeText.dateTime(holdUntil));
        }
        v.put("link", "/orders/" + orderNo);
        return v;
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
            v.put("choiceDeadline", e.deadlineAt() == null ? NoticeText.deadlineFallback() : date(e.deadlineAt()));
            send(
                    "AftersaleChoiceRequired",
                    AftersaleMailListener.PACKAGE_LOST_CHOICE,
                    "INBOX:" + AftersaleMailListener.PACKAGE_LOST_CHOICE + ":" + e.aftersaleNo(),
                    e.userId(),
                    v);
        } else {
            v.put("statusText", NoticeText.awaitingChoice());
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
        v.put("couponName", NoticeText.couponName(e.name()));
        v.put("validTo", e.validTo() == null ? "" : date(e.validTo()));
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
        return NoticeText.closeReason(reason, wasPaid);
    }

    /** 只对买家有意义的节点发站内信；其他内部状态（INTERCEPTING 等）不发。文字按站点语言（{@link NoticeText}）。 */
    static String aftersaleStatus(String to) {
        return NoticeText.aftersaleStatus(to);
    }

    static String date(java.time.Instant at) {
        return NoticeText.date(at);
    }

    static String money(Money m) {
        return NoticeText.money(m);
    }
}
