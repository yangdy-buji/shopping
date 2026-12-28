package com.yuanyuan.notification.application;

import com.yuanyuan.common.event.NoLockRetry;
import com.yuanyuan.events.fulfillment.PickupOverdue;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.api.RecipientResolver;
import com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;

/**
 * 自提逾期未取的短信（变更 cn-#144，设计 24 页 §5.7）：自提只有这一种发短信，其余走站内信。每个保留期一条，发到买家账号绑定的手机号；
 * 映射缺省停用，短信模板审核通过后在后台启用。只传模板用到的变量，不带取货码。
 */
@Component
@NoLockRetry
class PickupSmsListener {

    private static final Logger log = LoggerFactory.getLogger(PickupSmsListener.class);
    static final String TEMPLATE = "PICKUP_OVERDUE";

    private final EventTemplateMappingMapper mappings;
    private final NotificationSendApi sender;
    private final RecipientResolver recipients;

    PickupSmsListener(EventTemplateMappingMapper mappings, NotificationSendApi sender, RecipientResolver recipients) {
        this.mappings = mappings;
        this.sender = sender;
        this.recipients = recipients;
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(PickupOverdue e) {
        if (mappings.smsEnabled("PickupOverdue", "BUYER", TEMPLATE) == 0) {
            return;
        }
        Optional<String> phone = recipients.buyerPhone(e.buyerId());
        if (phone.isEmpty()) {
            log.info("pickup overdue sms skipped, no phone: delivery={}", e.deliveryNo());
            return;
        }
        sender.sendForEvent(new NotificationSendApi.SendNowCommand(
                TEMPLATE + ":" + e.eventId(),
                TEMPLATE,
                "SMS",
                "BUYER",
                e.buyerId(),
                phone.get(),
                Map.of("orderNo", e.orderNo(), "storeName", e.storeName())));
    }
}
