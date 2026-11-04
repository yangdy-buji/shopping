package com.yuanyuan.notification.application;

import com.yuanyuan.events.product.PriceApprovalRequested;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;

/**
 * 改价待审批通知（管理后台 #21“提交时通知审批人”，变更 iteration-5 #250）：PriceApprovalRequested → 运营邮件 PRICE_APPROVAL_REQUESTED，
 * 收件人 shop.notification.ops-email（设计写“站内信”，管理员站内信未实现；待办卡片 PRICE_APPROVAL_PENDING 已有）。去重靠发送日志。
 */
@Component
class PriceApprovalMailListener {

    private static final Logger log = LoggerFactory.getLogger(PriceApprovalMailListener.class);
    static final String EVENT = "PriceApprovalRequested";
    static final String TEMPLATE = "PRICE_APPROVAL_REQUESTED";

    private final EventTemplateMappingMapper mappings;
    private final NotificationSendApi sender;
    private final String opsEmail;
    private final String adminBaseUrl;

    PriceApprovalMailListener(
            EventTemplateMappingMapper mappings,
            NotificationSendApi sender,
            @Value("${shop.notification.ops-email:}") String opsEmail,
            @Value("${shop.admin.base-url:http://localhost:8001}") String adminBaseUrl) {
        this.mappings = mappings;
        this.sender = sender;
        this.opsEmail = opsEmail;
        this.adminBaseUrl = adminBaseUrl;
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(PriceApprovalRequested e) {
        if (!mappings.templates(EVENT, "OPS").contains(TEMPLATE)) {
            return;
        }
        if (opsEmail == null || opsEmail.isBlank()) {
            log.warn("ops mail skipped, shop.notification.ops-email not configured: template={}", TEMPLATE);
            return;
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("offerId", String.valueOf(e.offerId()));
        v.put("hits", e.hits() == null ? "" : String.join(", ", e.hits()));
        v.put("adminUrl", adminBaseUrl + "/prices");
        sender.sendForEvent(new NotificationSendApi.SendNowCommand(
                TEMPLATE + ":" + e.changeRequestId(), TEMPLATE, "EMAIL", "ADMIN", 0L, opsEmail, v));
    }
}
