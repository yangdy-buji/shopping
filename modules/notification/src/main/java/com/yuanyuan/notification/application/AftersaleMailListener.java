package com.yuanyuan.notification.application;

import com.yuanyuan.common.event.NoLockRetry;
import com.yuanyuan.events.aftersale.AftersaleCreated;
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
 * 售后邮件（变更 iteration-4 #392）：包裹退回发件人、仓库收回后售后建系统单（AftersaleCreated，systemTrigger = RETURN_TO_SENDER）→
 * AFTERSALE_RETURNED_TO_SENDER：告诉买家包裹被退回，附售后详情链接（地址原因可在 7 天内选择改地址免费重发，否则退款；其余原因直接退款）。
 * 邮件变量只有订单号、售后单号与链接，不含地址。映射与模板见 V202612222105；收件人经 RecipientResolver 按 userId 解析。
 */
@Component
@NoLockRetry
class AftersaleMailListener {

    private static final Logger log = LoggerFactory.getLogger(AftersaleMailListener.class);
    static final String TEMPLATE = "AFTERSALE_RETURNED_TO_SENDER";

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
}
