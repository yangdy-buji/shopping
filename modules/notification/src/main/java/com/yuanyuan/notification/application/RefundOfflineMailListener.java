package com.yuanyuan.notification.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.event.NoLockRetry;
import com.yuanyuan.events.payment.RefundFailed;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.api.RecipientResolver;
import com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper;
import com.yuanyuan.notification.infrastructure.OrderDigestMapper;
import com.yuanyuan.notification.infrastructure.OrderDigestRow;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;

/**
 * 退款永久失败、转线下退款时告诉买家（变更 iteration-5 #553，补 #486 只发运营）：主流电商做法——原路退不回去时主动说明会怎么退，不让买家以为钱丢了。
 * 交易类邮件 + 站内信；只在 permanent = true 时发（可重试的失败买家不需要知道）。买家取自 OrderCreated 登记（与 PAID_AFTER_CLOSED 相同）。
 * requestId 按退款单号：同一笔退款财务重试后再失败不再打扰买家。不含卡号与失败码。
 */
@Component
@NoLockRetry
class RefundOfflineMailListener {

    private static final Logger log = LoggerFactory.getLogger(RefundOfflineMailListener.class);
    static final String TEMPLATE = "REFUND_OFFLINE_REQUIRED";
    static final String EVENT = "RefundFailed";

    private final EventTemplateMappingMapper mappings;
    private final NotificationSendApi sender;
    private final RecipientResolver recipients;
    private final OrderDigestMapper digests;
    private final String buyerBaseUrl;

    RefundOfflineMailListener(
            EventTemplateMappingMapper mappings,
            NotificationSendApi sender,
            RecipientResolver recipients,
            OrderDigestMapper digests,
            @Value("${shop.buyer.base-url:http://localhost:8000}") String buyerBaseUrl) {
        this.mappings = mappings;
        this.sender = sender;
        this.recipients = recipients;
        this.digests = digests;
        this.buyerBaseUrl = buyerBaseUrl;
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(RefundFailed e) {
        if (!e.permanent() || e.parentOrderNo() == null || e.parentOrderNo().isBlank()) {
            return;
        }
        OrderDigestRow created = digests.selectOne(new QueryWrapper<OrderDigestRow>()
                .eq("parent_order_no", e.parentOrderNo())
                .eq("order_no", "")
                .eq("kind", "CREATED"));
        if (created == null || created.userId == null || created.userId <= 0) {
            log.warn("refund offline notice skipped, buyer unknown: refundNo={}", e.refundNo());
            return;
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("orderNo", e.parentOrderNo());
        v.put("amount", InboxListener.money(e.amount()));
        v.put("ordersUrl", buyerBaseUrl + "/orders");
        v.put("contactUrl", buyerBaseUrl + "/contact");
        v.put("link", "/orders");
        String requestId = TEMPLATE + ":" + e.refundNo();
        if (mappings.inboxEnabled(EVENT, "BUYER", TEMPLATE) > 0) {
            sender.sendForEvent(new NotificationSendApi.SendNowCommand(
                    "INBOX:" + requestId, TEMPLATE, "INBOX", "BUYER", created.userId, null, v));
        }
        if (!mappings.templates(EVENT, "BUYER").contains(TEMPLATE)) {
            return;
        }
        Optional<RecipientResolver.Recipient> to = recipients.resolve(created.userId);
        if (to.isEmpty() || to.get().email() == null) {
            log.info("refund offline mail skipped, no recipient: refundNo={}", e.refundNo());
            return;
        }
        sender.sendForEvent(new NotificationSendApi.SendNowCommand(
                requestId, TEMPLATE, "EMAIL", "BUYER", created.userId, to.get().email(), v));
    }
}
