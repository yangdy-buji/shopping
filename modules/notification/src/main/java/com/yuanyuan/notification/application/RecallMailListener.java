package com.yuanyuan.notification.application;

import com.yuanyuan.common.event.NoLockRetry;
import com.yuanyuan.events.trade.OrderRecallRefundRequired;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.api.RecipientResolver;
import com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper;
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
 * 召回通知（通知与统计 §2：OrderRecallRefundRequired → 买家邮件 + 站内信 PRODUCT_RECALL，TRANSACTIONAL；变更 iteration-5 #71）。
 * 只处理召回（recallNo 非空；单纯封禁不发）。事务类消息：营销退订不影响，硬退信 / 投诉（抑制名单 scope = ALL）仍抑制——由
 * NotificationSendService 统一判定。每个子单一封（requestId = PRODUCT_RECALL:召回单号:子单号），变量只有订单号、召回标题、补救方式与链接。
 */
@Component
@NoLockRetry
class RecallMailListener {

    private static final Logger log = LoggerFactory.getLogger(RecallMailListener.class);
    static final String TEMPLATE = "PRODUCT_RECALL";
    static final String EVENT = "OrderRecallRefundRequired";

    private final EventTemplateMappingMapper mappings;
    private final NotificationSendApi sender;
    private final RecipientResolver recipients;
    private final String buyerBaseUrl;

    RecallMailListener(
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
    void on(OrderRecallRefundRequired e) {
        if (e.recallNo() == null || e.userId() <= 0) {
            return;
        }
        // 邮件与站内信各判各的（渠道可在后台分别调整，变更 iteration-5 #260）
        boolean email = mappings.templates(EVENT, "BUYER").contains(TEMPLATE);
        boolean inbox = mappings.inboxEnabled(EVENT, "BUYER", TEMPLATE) > 0;
        if (!email && !inbox) {
            return;
        }
        Map<String, String> v = variables(e, buyerBaseUrl);
        String requestId = TEMPLATE + ":" + e.recallNo() + ":" + e.bizNo();
        if (inbox) {
            Map<String, String> inboxVars = new LinkedHashMap<>(v);
            inboxVars.put("link", "/recalls/" + e.recallNo());
            sender.sendForEvent(new NotificationSendApi.SendNowCommand(
                    "INBOX:" + requestId, TEMPLATE, "INBOX", "BUYER", e.userId(), null, inboxVars));
        }
        if (!email) {
            return;
        }
        Optional<RecipientResolver.Recipient> to = recipients.resolve(e.userId());
        if (to.isEmpty() || to.get().email() == null) {
            log.info("recall mail skipped, no recipient: recall={} order={}", e.recallNo(), e.bizNo());
            return;
        }
        sender.sendForEvent(new NotificationSendApi.SendNowCommand(
                requestId, TEMPLATE, "EMAIL", "BUYER", e.userId(), to.get().email(), v));
    }

    static Map<String, String> variables(OrderRecallRefundRequired e, String baseUrl) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("orderNo", e.bizNo());
        v.put("recallNo", e.recallNo());
        v.put("recallTitle", e.recallTitle() == null ? "Product safety recall" : e.recallTitle());
        v.put("remedyText", remedyText(e.remedy()));
        v.put("recallUrl", baseUrl + "/recalls/" + e.recallNo());
        return v;
    }

    /** 补救方式的英文说明（邮件正文变量）。 */
    static String remedyText(String remedy) {
        if (remedy == null) {
            return "a refund";
        }
        return switch (remedy) {
            case "REPLACE" -> "a free replacement";
            case "REPAIR" -> "a free repair";
            default -> "a full refund";
        };
    }
}
