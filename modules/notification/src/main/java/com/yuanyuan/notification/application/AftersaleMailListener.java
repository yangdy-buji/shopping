package com.yuanyuan.notification.application;

import com.yuanyuan.common.event.NoLockRetry;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.aftersale.AftersaleChoiceRequired;
import com.yuanyuan.events.aftersale.AftersaleCreated;
import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.aftersale.AftersaleStatusChanged;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.api.RecipientResolver;
import com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;

/**
 * 售后邮件（变更 iteration-4 #392）：包裹退回发件人、仓库收回后售后建系统单（AftersaleCreated，systemTrigger = RETURN_TO_SENDER）→
 * AFTERSALE_RETURNED_TO_SENDER：告诉买家包裹被退回，附售后详情链接（地址原因可在 7 天内选择改地址免费重发，否则退款；其余原因直接退款）。
 * 邮件变量只有订单号、售后单号与链接，不含地址。映射与模板见 V202612222105；收件人经 RecipientResolver 按 userId 解析。
 *
 * <p>关键节点邮件（变更 iteration-5 #320，设计“关键节点”按主流电商口径：批准、退款必发，其余节点只有站内信）：
 * <ul>
 *   <li>进入 WAIT_BUYER_RETURN → RETURN_APPROVED（按退货方式写寄回说明；面单在退货详情页）
 *   <li>AftersaleRefunded → REFUND_ISSUED（区分首扫即退、到仓验收后、其他）；冷静期取消 → ORDER_CANCELED
 *   <li>AftersaleChoiceRequired（丢件）→ PACKAGE_LOST_CHOICE：带选择入口与截止时间（#321）
 * </ul>
 */
@Component
@NoLockRetry
class AftersaleMailListener {

    private static final Logger log = LoggerFactory.getLogger(AftersaleMailListener.class);
    static final String TEMPLATE = "AFTERSALE_RETURNED_TO_SENDER";
    static final String RETURN_APPROVED = "RETURN_APPROVED";
    static final String REFUND_ISSUED = "REFUND_ISSUED";
    static final String ORDER_CANCELED = "ORDER_CANCELED";
    static final String PACKAGE_LOST_CHOICE = "PACKAGE_LOST_CHOICE";
    private static final String WAIT_BUYER_RETURN = "WAIT_BUYER_RETURN";
    private static final String BUYER_CANCEL_IN_COOLING = "BUYER_CANCEL_IN_COOLING";
    private static final String LOST_CHOICE = "LOST_CHOICE";
    private static final DateTimeFormatter DAY =
            DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US).withZone(SiteContext.businessZone());

    private final EventTemplateMappingMapper mappings;
    private final NotificationSendApi sender;
    private final RecipientResolver recipients;
    private final String buyerBaseUrl;

    AftersaleMailListener(
            EventTemplateMappingMapper mappings,
            NotificationSendApi sender,
            RecipientResolver recipients,
            @Value("${shop.buyer.base-url:http://localhost:8000}") String buyerBaseUrl) {
        this.mappings = mappings;
        this.sender = sender;
        this.recipients = recipients;
        this.buyerBaseUrl = buyerBaseUrl;
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(AftersaleCreated e) {
        if (!"RETURN_TO_SENDER".equals(e.systemTrigger()) || e.userId() <= 0) {
            return;
        }
        if (!mappings.templates("AftersaleCreated", "BUYER").contains(TEMPLATE)) {
            return;
        }
        Optional<RecipientResolver.Recipient> to = recipients.resolve(e.userId());
        if (to.isEmpty() || to.get().email() == null) {
            log.info("aftersale mail skipped, no recipient: template={}", TEMPLATE);
            return;
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("orderNo", e.orderNo());
        v.put("aftersaleNo", e.aftersaleNo());
        v.put("returnUrl", buyerBaseUrl + "/returns/" + e.aftersaleNo());
        sender.sendForEvent(new NotificationSendApi.SendNowCommand(
                TEMPLATE + ":" + e.aftersaleNo(),
                TEMPLATE,
                "EMAIL",
                "BUYER",
                e.userId(),
                to.get().email(),
                v));
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(AftersaleStatusChanged e) {
        if (!WAIT_BUYER_RETURN.equals(e.to()) || "RETURNLESS".equals(e.returnMethod())) {
            return;
        }
        Map<String, String> v = base(e.orderNo(), e.aftersaleNo());
        v.put("returnInstructions", returnInstructions(e.returnMethod()));
        v.put(
                "returnByLine",
                e.nodeDeadlineAt() == null ? "" : " Please send it back by " + day(e.nodeDeadlineAt()) + ".");
        send("AftersaleStatusChanged", RETURN_APPROVED, RETURN_APPROVED + ":" + e.aftersaleNo(), e.userId(), v);
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(AftersaleRefunded e) {
        String template = BUYER_CANCEL_IN_COOLING.equals(e.systemTrigger()) ? ORDER_CANCELED : REFUND_ISSUED;
        Map<String, String> v = base(e.orderNo(), e.aftersaleNo());
        v.put("refundAmount", InboxListener.money(e.refundTotal()));
        v.put("refundNote", refundNote(e));
        send("AftersaleRefunded", template, template + ":" + refundKey(e), e.userId(), v);
    }

    /** 去重键：退款单号；退款总额为 0（如零元单取消，变更 iteration-5 #781）没有退款单，用售后单号，避免各单共用 “null”。 */
    static String refundKey(AftersaleRefunded e) {
        return e.refundNo() != null ? e.refundNo() : e.aftersaleNo();
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(AftersaleChoiceRequired e) {
        if (!LOST_CHOICE.equals(e.choiceNode())) {
            return; // 退回发件人的邮件由 AftersaleCreated 发（AFTERSALE_RETURNED_TO_SENDER）
        }
        Map<String, String> v = base(e.orderNo(), e.aftersaleNo());
        v.put("choiceDeadline", e.deadlineAt() == null ? "the deadline" : day(e.deadlineAt()));
        send(
                "AftersaleChoiceRequired",
                PACKAGE_LOST_CHOICE,
                PACKAGE_LOST_CHOICE + ":" + e.aftersaleNo(),
                e.userId(),
                v);
    }

    /** 收件人解析不到或映射停用时跳过；requestId 含单号，重投不重发。 */
    private void send(String eventType, String template, String requestId, long userId, Map<String, String> v) {
        if (userId <= 0 || !mappings.templates(eventType, "BUYER").contains(template)) {
            return;
        }
        Optional<RecipientResolver.Recipient> to = recipients.resolve(userId);
        if (to.isEmpty() || to.get().email() == null) {
            log.info("aftersale mail skipped, no recipient: template={}", template);
            return;
        }
        sender.sendForEvent(new NotificationSendApi.SendNowCommand(
                requestId, template, "EMAIL", "BUYER", userId, to.get().email(), v));
    }

    private Map<String, String> base(String orderNo, String aftersaleNo) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("orderNo", orderNo);
        v.put("aftersaleNo", aftersaleNo);
        v.put("returnUrl", buyerBaseUrl + "/returns/" + aftersaleNo);
        return v;
    }

    static String returnInstructions(String returnMethod) {
        if (returnMethod == null) {
            return "The return details page shows how to send the item back.";
        }
        return switch (returnMethod) {
            case "PREPAID_LABEL" ->
                "Your prepaid label is on the return details page. Print it and drop off the package.";
            case "QR_CODE" -> "Your drop-off QR code is on the return details page. No printing needed.";
            case "BUYER_SELF" ->
                "Please ship the item back yourself and enter the tracking number on the return details page.";
            default -> "The return details page shows how to send the item back.";
        };
    }

    static String refundNote(AftersaleRefunded e) {
        if (e.refundOnScan()) {
            return "We issued it as soon as the carrier scanned your return, before it reached us.";
        }
        if ("RETURN_REFUND".equals(e.type())) {
            return "We issued it after receiving and checking your return.";
        }
        return "";
    }

    private static String day(Instant at) {
        return DAY.format(at);
    }
}
