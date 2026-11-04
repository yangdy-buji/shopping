package com.yuanyuan.notification.application;

import com.yuanyuan.common.event.NoLockRetry;
import com.yuanyuan.events.user.StockAlertTriggered;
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
 * 到货邮件（通知与统计 §2：StockAlertTriggered → BACK_IN_STOCK；切片 U1，变更 iteration-5 #200–#202）。合规判定在 {@link SendPolicy}。
 * 幂等键含这一轮订阅的区分值：重新订阅复用同一行，第二次到货要能再发。收件人按 buyerId 解析，账号已注销时跳过；变量不含个人信息。
 */
@Component
@NoLockRetry
class StockAlertMailListener {

    private static final Logger log = LoggerFactory.getLogger(StockAlertMailListener.class);
    static final String EVENT = "StockAlertTriggered";

    private final EventTemplateMappingMapper mappings;
    private final NotificationSendApi sender;
    private final RecipientResolver recipients;
    private final String buyerBaseUrl;

    StockAlertMailListener(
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
    void on(StockAlertTriggered e) {
        if (!mappings.templates(EVENT, "BUYER").contains(SendPolicy.BACK_IN_STOCK_TEMPLATE)) {
            return;
        }
        Optional<RecipientResolver.Recipient> to = recipients.resolve(e.buyerId());
        if (to.isEmpty() || to.get().email() == null) {
            log.info("back-in-stock mail skipped, no recipient: alertId={}", e.alertId());
            return;
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("productTitle", e.productTitle());
        v.put("productUrl", link(buyerBaseUrl, e.productUrl()));
        sender.sendForEvent(new NotificationSendApi.SendNowCommand(
                SendPolicy.BACK_IN_STOCK_TEMPLATE + ":" + e.alertId() + ":" + e.cycle(),
                SendPolicy.BACK_IN_STOCK_TEMPLATE,
                "EMAIL",
                "BUYER",
                e.buyerId(),
                to.get().email(),
                v));
    }

    static String link(String baseUrl, String path) {
        String utm = "utm_source=email&utm_medium=email&utm_campaign=back_in_stock";
        return baseUrl + path + (path.contains("?") ? "&" : "?") + utm;
    }
}
