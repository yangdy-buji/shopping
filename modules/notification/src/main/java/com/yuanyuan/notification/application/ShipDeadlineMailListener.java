package com.yuanyuan.notification.application;

import com.yuanyuan.common.event.NoLockRetry;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.fulfillment.ShipDeadlineAlert;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;

/** 发货期限的运营邮件（中国站，cn-#166）：快到期与已超期各一封，发到 shop.notification.ops-email。只有单号、期限与后台链接，不含买家信息。 */
@Component
@NoLockRetry
class ShipDeadlineMailListener {

    private static final Logger log = LoggerFactory.getLogger(ShipDeadlineMailListener.class);
    static final String TEMPLATE = "SHIP_DEADLINE_ALERT";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final EventTemplateMappingMapper mappings;
    private final NotificationSendApi sender;
    private final String opsEmail;
    private final String adminBaseUrl;

    ShipDeadlineMailListener(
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
    void on(ShipDeadlineAlert e) {
        if (!mappings.templates("ShipDeadlineAlert", "OPS").contains(TEMPLATE)) {
            return;
        }
        if (opsEmail == null || opsEmail.isBlank()) {
            log.warn("ops mail skipped, shop.notification.ops-email not configured: template={}", TEMPLATE);
            return;
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("orderNo", e.orderNo());
        v.put("deliveryNo", e.deliveryNo());
        v.put("state", e.overdue() ? "已超过发货期限" : "24 小时内到发货期限");
        v.put("shipBy", TIME.format(e.shipBy().atZone(SiteContext.businessZone())));
        v.put("adminUrl", adminBaseUrl + "/fulfillment/shipping");
        sender.sendForEvent(new NotificationSendApi.SendNowCommand(
                TEMPLATE + ":" + e.eventId(), TEMPLATE, "EMAIL", "ADMIN", 0L, opsEmail, v));
    }
}
