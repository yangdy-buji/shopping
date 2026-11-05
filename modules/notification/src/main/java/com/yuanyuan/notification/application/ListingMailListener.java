package com.yuanyuan.notification.application;

import com.yuanyuan.common.event.NoLockRetry;
import com.yuanyuan.events.product.ListingReviewOverdue;
import com.yuanyuan.events.product.ProductSubmissionReviewed;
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
import org.springframework.transaction.annotation.Propagation;

/**
 * 发品审核超时的运营邮件（切片 U4，变更 iteration-5 #274）。收件人 shop.notification.ops-email（为空时不发、只记日志）；
 * 只有提交单号、时间与后台链接。一批超时的提交一封，按事件号幂等。
 */
@Component
@NoLockRetry
class ListingMailListener {

    private static final Logger log = LoggerFactory.getLogger(ListingMailListener.class);
    private static final String TEMPLATE = "LISTING_REVIEW_OVERDUE";
    private static final String REVIEWED = "SUBMISSION_REVIEWED";
    private static final DateTimeFormatter DUE =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneOffset.UTC);

    private final EventTemplateMappingMapper mappings;
    private final NotificationSendApi sender;
    private final String opsEmail;
    private final String adminBaseUrl;

    ListingMailListener(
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
    void on(ListingReviewOverdue e) {
        if (!mappings.templates("ListingReviewOverdue", "OPS").contains(TEMPLATE)) {
            return;
        }
        if (opsEmail == null || opsEmail.isBlank()) {
            log.warn("ops mail skipped, shop.notification.ops-email not configured: template={}", TEMPLATE);
            return;
        }
        String listed = String.join(", ", e.submissionNos());
        if (e.count() > e.submissionNos().size()) {
            listed += " and " + (e.count() - e.submissionNos().size()) + " more";
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("count", String.valueOf(e.count()));
        v.put("oldestDeadline", DUE.format(e.oldestDeadlineAt()));
        v.put("submissionNos", listed);
        v.put("adminUrl", adminBaseUrl + "/listing/submissions?overdue=1");
        sender.sendForEvent(new NotificationSendApi.SendNowCommand(
                TEMPLATE + ":" + e.eventId(), TEMPLATE, "EMAIL", "ADMIN", 0L, opsEmail, v));
    }

    /**
     * 发品协议的产品提交审核结果（通知 §2，变更 iteration-5 #487，取代 #347 的推后）：只发给 listingTaskId 非空的提交，提交方是外部工具，看不到后台；
     * 后台自己建的提交由同一批运营审核，不发。一期自营，收件人是运营邮箱，二期按商家发。
     */
    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(ProductSubmissionReviewed e) {
        if (e.listingTaskId() == null
                || !mappings.templates("ProductSubmissionReviewed", "OPS").contains(REVIEWED)) {
            return;
        }
        if (opsEmail == null || opsEmail.isBlank()) {
            log.warn("ops mail skipped, shop.notification.ops-email not configured: template={}", REVIEWED);
            return;
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("submissionId", String.valueOf(e.submissionId()));
        v.put("result", e.approved() ? "approved" : "rejected");
        v.put("listingTaskId", String.valueOf(e.listingTaskId()));
        v.put("adminUrl", adminBaseUrl + "/listing/submissions");
        sender.sendForEvent(new NotificationSendApi.SendNowCommand(
                REVIEWED + ":" + e.submissionId() + ":" + e.eventId(), REVIEWED, "EMAIL", "ADMIN", 0L, opsEmail, v));
    }
}
