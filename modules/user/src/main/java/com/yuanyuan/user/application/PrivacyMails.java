package com.yuanyuan.user.application;

import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.user.api.PrivacyRequestType;
import com.yuanyuan.user.domain.PrivacyRules;
import com.yuanyuan.user.infrastructure.PrivacyRequestRow;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 隐私请求邮件（经 sendNow；一期收尾 A1，设计变更 iteration-4 #307）：完成、延期、驳回通知（买家账号邮箱），到期前提醒（运营邮箱
 * shop.notification.ops-email），注销确认 ACCOUNT_CLOSED（去标识化之前发送）。发送失败只记请求号，不影响处理。
 */
@Component
class PrivacyMails {

    private static final Logger log = LoggerFactory.getLogger(PrivacyMails.class);

    private final NotificationSendApi notifications;
    private final String buyerBaseUrl;
    private final String adminBaseUrl;
    private final String opsEmail;

    PrivacyMails(
            NotificationSendApi notifications,
            @Value("${shop.buyer.base-url:http://localhost:8000}") String buyerBaseUrl,
            @Value("${shop.admin.base-url:http://localhost:8001}") String adminBaseUrl,
            @Value("${shop.notification.ops-email:}") String opsEmail) {
        this.notifications = notifications;
        this.buyerBaseUrl = buyerBaseUrl;
        this.adminBaseUrl = adminBaseUrl;
        this.opsEmail = opsEmail;
    }

    void completed(PrivacyRequestRow r, long userId, String email) {
        Map<String, String> v = base(r);
        boolean export = PrivacyRequestType.ACCESS.name().equals(r.type)
                || PrivacyRequestType.EXPORT.name().equals(r.type);
        v.put(
                "resultLine",
                export
                        ? "Your data is ready. Sign in and open Your Privacy Choices to download it within 30 days."
                        : "We have completed your request.");
        v.put("noteLine", r.completionNote == null || r.completionNote.isBlank() ? "" : r.completionNote);
        send("privacy-done-" + r.requestNo, "PRIVACY_REQUEST_COMPLETED", "BUYER", userId, email, v);
    }

    void extended(PrivacyRequestRow r, long userId, String email, Instant newDue) {
        Map<String, String> v = base(r);
        v.put("newDueDate", PrivacyRules.formatDueDate(newDue));
        v.put("reason", r.extensionReason == null ? "" : r.extensionReason);
        send("privacy-ext-" + r.requestNo, "PRIVACY_REQUEST_EXTENDED", "BUYER", userId, email, v);
    }

    void rejected(PrivacyRequestRow r, long userId, String email) {
        Map<String, String> v = base(r);
        v.put("reason", r.rejectReason == null ? "" : r.rejectReason);
        send("privacy-rej-" + r.requestNo, "PRIVACY_REQUEST_REJECTED", "BUYER", userId, email, v);
    }

    /** 到期前提醒（运营）：只有请求号、类型与截止日期，不含买家信息。 */
    boolean dueSoon(PrivacyRequestRow r, Instant effectiveDue) {
        if (opsEmail == null || opsEmail.isBlank()) {
            log.warn(
                    "privacy due reminder skipped, shop.notification.ops-email not configured: requestNo={}",
                    r.requestNo);
            return false;
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("requestNo", r.requestNo);
        v.put("requestType", r.type);
        v.put("dueDate", PrivacyRules.formatDueDate(effectiveDue));
        v.put("adminUrl", adminBaseUrl + "/privacy/requests/" + r.requestNo);
        // 请求号带上生效截止日：延期后按新截止再提醒一次（发送日志按 requestId 幂等）
        String requestId = "privacy-due-" + r.requestNo + "-" + effectiveDue.getEpochSecond() / 86_400L;
        return send(requestId, "PRIVACY_REQUEST_DUE_SOON", "ADMIN", 0, opsEmail, v);
    }

    /** 注销确认：在账号去标识化之前调用（之后邮箱不复存在）。 */
    void accountClosed(String requestNo, long userId, String email) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("requestNo", requestNo);
        v.put("contactUrl", buyerBaseUrl + "/contact");
        send("account-closed-" + requestNo, "ACCOUNT_CLOSED", "BUYER", userId, email, v);
    }

    private Map<String, String> base(PrivacyRequestRow r) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("requestNo", r.requestNo);
        v.put("requestType", PrivacyRules.phrase(PrivacyRequestType.valueOf(r.type)));
        v.put("requestsUrl", buyerBaseUrl + "/privacy-choices");
        return v;
    }

    private boolean send(
            String requestId,
            String template,
            String recipientType,
            long recipientId,
            String to,
            Map<String, String> v) {
        if (to == null || to.isBlank()) {
            return false;
        }
        try {
            notifications.sendNow(new NotificationSendApi.SendNowCommand(
                    requestId, template, "EMAIL", recipientType, recipientId, to, v));
            return true;
        } catch (RuntimeException e) {
            log.warn(
                    "privacy mail not sent: template={} requestId={} cause={}",
                    template,
                    requestId,
                    e.getClass().getSimpleName());
            return false;
        }
    }
}
