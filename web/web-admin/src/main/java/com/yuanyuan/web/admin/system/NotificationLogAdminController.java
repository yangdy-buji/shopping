package com.yuanyuan.web.admin.system;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.notification.api.NotificationBroadcastApi;
import com.yuanyuan.notification.api.NotificationLogApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * “内容与通知 / 发送日志”（管理后台 #15，变更 iteration-5 #530；权限 notification:log）。日志不存正文与明文地址；按邮箱查的查询本身记审计，
 * 审计里只有邮箱哈希前缀（谁查过谁要可追溯，但审计不能变成明文邮箱的副本）。
 */
@Tag(name = "admin-notification-log")
@RestController
@RequestMapping("/api/admin/v1/notification")
@RequirePermission(Permissions.NOTIFICATION_LOG)
class NotificationLogAdminController {

    private final NotificationLogApi logs;
    private final NotificationBroadcastApi broadcasts;
    private final AuditApi audit;

    NotificationLogAdminController(NotificationLogApi logs, NotificationBroadcastApi broadcasts, AuditApi audit) {
        this.logs = logs;
        this.broadcasts = broadcasts;
        this.audit = audit;
    }

    record NotifySendLogItem(
            String messageNo,
            String eventId,
            String templateCode,
            int templateVersion,
            String templateLocale,
            String channel,
            String recipientType,
            String recipientId,
            String addressHashPrefix,
            String status,
            String provider,
            String errorCode,
            int retryCount,
            Instant createdAt,
            Instant updatedAt) {
        static NotifySendLogItem of(NotificationLogApi.SendLogView v) {
            return new NotifySendLogItem(
                    v.messageNo(),
                    v.eventId(),
                    v.templateCode(),
                    v.templateVersion(),
                    v.templateLocale(),
                    v.channel(),
                    v.recipientType(),
                    v.recipientId(),
                    v.addressHashPrefix(),
                    v.status(),
                    v.provider(),
                    v.errorCode(),
                    v.retryCount(),
                    v.createdAt(),
                    v.updatedAt());
        }
    }

    record NotifyBroadcastItem(
            String id,
            String templateCode,
            String slug,
            int versionNo,
            String status,
            int sentCount,
            int failedCount,
            Instant effectiveAt,
            Instant createdAt,
            Instant updatedAt) {}

    @Operation(operationId = "notifySearchLog", summary = "发送日志查询（至少一个条件；查询记审计）")
    @GetMapping("/send-log")
    PageResult<NotifySendLogItem> search(
            @RequestParam(required = false) String email,
            @RequestParam(required = false) String recipientType,
            @RequestParam(required = false) Long recipientId,
            @RequestParam(required = false) String messageNo,
            @RequestParam(required = false) String eventId,
            @RequestParam(required = false) String templateCode,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        PageResult<NotificationLogApi.SendLogView> p = logs.search(
                new NotificationLogApi.SendLogQuery(
                        email, recipientType, recipientId, messageNo, eventId, templateCode, status, from, to),
                new PageQuery(page, size));
        Map<String, Object> detail = new LinkedHashMap<>();
        if (email != null && !email.isBlank()) {
            detail.put("emailHashPrefix", Hashes.emailHash(email).substring(0, 8));
        }
        detail.put("recipientId", recipientId == null ? null : String.valueOf(recipientId));
        detail.put("messageNo", messageNo);
        detail.put("eventId", eventId);
        detail.put("templateCode", templateCode);
        detail.put("total", p.total());
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                op,
                MerchantApi.SELF_SELLER_ID,
                "notification:log:search",
                "NOTIFICATION_LOG",
                "-",
                detail,
                null,
                http.getRemoteAddr()));
        return new PageResult<>(p.items().stream().map(NotifySendLogItem::of).toList(), p.total(), p.page(), p.size());
    }

    @Operation(operationId = "notifyListBroadcasts", summary = "分批告知进度（政策重大变更）")
    @GetMapping("/broadcasts")
    List<NotifyBroadcastItem> broadcasts() {
        return broadcasts.listRecent(20).stream()
                .map(b -> new NotifyBroadcastItem(
                        b.id(),
                        b.templateCode(),
                        b.slug(),
                        b.versionNo(),
                        b.status(),
                        b.sentCount(),
                        b.failedCount(),
                        b.effectiveAt(),
                        b.createdAt(),
                        b.updatedAt()))
                .toList();
    }
}
