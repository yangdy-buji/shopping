package com.yuanyuan.notification.application;

import com.yuanyuan.common.event.NoLockRetry;
import com.yuanyuan.events.cs.CaseSlaEscalated;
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
 * 工单超时升级的运营邮件（变更 iteration-5 #364）。一期只有运营邮箱 shop.notification.ops-email（为空时不发、只记日志），角色写在正文里；
 * 按角色查员工邮箱没有做（工作台待办 CASE_ESCALATED 按权限点展示）。只有工单号、级别与后台链接。
 */
@Component
@NoLockRetry
class CaseSlaMailListener {

    private static final Logger log = LoggerFactory.getLogger(CaseSlaMailListener.class);
    private static final String TEMPLATE = "CASE_SLA_ESCALATED";

    private final EventTemplateMappingMapper mappings;
    private final NotificationSendApi sender;
    private final String opsEmail;
    private final String adminBaseUrl;

    CaseSlaMailListener(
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
    void on(CaseSlaEscalated e) {
        if (!mappings.templates("CaseSlaEscalated", "OPS").contains(TEMPLATE)) {
            return;
        }
        if (opsEmail == null || opsEmail.isBlank()) {
            log.warn("ops mail skipped, shop.notification.ops-email not configured: template={}", TEMPLATE);
            return;
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("caseNo", e.caseNo());
        v.put("level", String.valueOf(e.level()));
        v.put("role", e.notifyRole());
        v.put("breach", "FIRST_RESPONSE".equals(e.breach()) ? "first response" : "resolution");
        v.put("queue", e.queueCode());
        v.put("priority", e.priority());
        v.put("adminUrl", adminBaseUrl + "/cs/cases/" + e.caseNo());
        sender.sendForEvent(new NotificationSendApi.SendNowCommand(
                TEMPLATE + ":" + e.eventId(), TEMPLATE, "EMAIL", "ADMIN", 0L, opsEmail, v));
    }
}
