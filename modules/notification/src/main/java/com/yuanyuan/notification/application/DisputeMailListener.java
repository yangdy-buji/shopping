package com.yuanyuan.notification.application;

import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.payment.DisputeEvidenceDue;
import com.yuanyuan.events.payment.DisputeOpened;
import com.yuanyuan.events.payment.EarlyFraudWarningReceived;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 拒付与早期欺诈预警的运营邮件（通知与统计 §2：DisputeOpened → 运营待办与邮件（含举证截止时间）；变更 iteration-4 #48）。
 * 收件人为运营邮箱 shop.notification.ops-email（为空时不发、只记日志）；邮件变量只有拒付号、父单号、金额、原因、截止时间与后台链接，不含买家个人信息。
 * 运营待办由管理后台拒付列表（按举证截止排序）承担，不另建待办表。
 */
@Component
class DisputeMailListener {

    private static final Logger log = LoggerFactory.getLogger(DisputeMailListener.class);
    private static final DateTimeFormatter DUE =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneOffset.UTC);

    private final ConsumedEventGuard guard;
    private final EventTemplateMappingMapper mappings;
    private final NotificationSendApi sender;
    private final String opsEmail;
    private final String adminBaseUrl;

    DisputeMailListener(
            ConsumedEventGuard guard,
            EventTemplateMappingMapper mappings,
            NotificationSendApi sender,
            @Value("${shop.notification.ops-email:}") String opsEmail,
            @Value("${shop.admin.base-url:http://localhost:8001}") String adminBaseUrl) {
        this.guard = guard;
        this.mappings = mappings;
        this.sender = sender;
        this.opsEmail = opsEmail;
        this.adminBaseUrl = adminBaseUrl;
    }

    @ApplicationModuleListener
    void on(DisputeOpened e) {
        if (!guard.firstTime(e.eventId(), "notification.disputeOpened")) {
            return;
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("disputeNo", e.disputeNo());
        v.put("parentOrderNo", e.parentOrderNo());
        v.put(
                "amount",
                e.amount() == null
                        ? ""
                        : e.amount().toPlainString() + " " + e.amount().currency());
        v.put("reason", e.reason() == null ? "unknown" : e.reason());
        v.put("evidenceDueBy", e.evidenceDueBy() == null ? "n/a" : DUE.format(e.evidenceDueBy()));
        v.put("adminUrl", adminBaseUrl + "/payment/disputes?keyword=" + e.disputeNo());
        send("DisputeOpened", "DISPUTE_OPENED", "DISPUTE_OPENED:" + e.disputeNo(), v);
    }

    @ApplicationModuleListener
    void on(EarlyFraudWarningReceived e) {
        if (!guard.firstTime(e.eventId(), "notification.earlyFraudWarning")) {
            return;
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("parentOrderNo", e.parentOrderNo());
        v.put("fraudType", e.fraudType() == null ? "unknown" : e.fraudType());
        v.put("adminUrl", adminBaseUrl + "/orders?keyword=" + e.parentOrderNo());
        send("EarlyFraudWarningReceived", "EARLY_FRAUD_WARNING", "EARLY_FRAUD_WARNING:" + e.warningId(), v);
    }

    /** 举证截止前 3 天提醒（DisputeEvidenceDue → DISPUTE_EVIDENCE_DUE；变更 iteration-4 #132）。 */
    @ApplicationModuleListener
    void on(DisputeEvidenceDue e) {
        if (!guard.firstTime(e.eventId(), "notification.disputeEvidenceDue")) {
            return;
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("disputeNo", e.disputeNo());
        v.put("parentOrderNo", e.parentOrderNo());
        v.put(
                "amount",
                e.amount() == null
                        ? ""
                        : e.amount().toPlainString() + " " + e.amount().currency());
        v.put("reason", e.reason() == null ? "unknown" : e.reason());
        v.put("evidenceDueBy", e.evidenceDueBy() == null ? "n/a" : DUE.format(e.evidenceDueBy()));
        v.put("draftReady", e.evidenceDraftReady() ? "yes" : "no");
        v.put("adminUrl", adminBaseUrl + "/payment/disputes?keyword=" + e.disputeNo());
        send("DisputeEvidenceDue", "DISPUTE_EVIDENCE_DUE", "DISPUTE_EVIDENCE_DUE:" + e.disputeNo(), v);
    }

    private void send(String eventType, String template, String requestId, Map<String, String> vars) {
        if (!mappings.templates(eventType, "OPS").contains(template)) {
            return;
        }
        if (opsEmail == null || opsEmail.isBlank()) {
            log.warn("ops mail skipped, shop.notification.ops-email not configured: template={}", template);
            return;
        }
        sender.sendNow(
                new NotificationSendApi.SendNowCommand(requestId, template, "EMAIL", "ADMIN", 0L, opsEmail, vars));
    }
}
