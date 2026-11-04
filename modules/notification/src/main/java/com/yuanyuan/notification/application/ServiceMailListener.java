package com.yuanyuan.notification.application;

import com.yuanyuan.common.event.NoLockRetry;
import com.yuanyuan.events.fulfillment.ProviderLicenseExpiring;
import com.yuanyuan.events.fulfillment.ProviderSuspended;
import com.yuanyuan.events.fulfillment.WorkOrderCancelled;
import com.yuanyuan.events.fulfillment.WorkOrderCompleted;
import com.yuanyuan.events.fulfillment.WorkOrderDispatched;
import com.yuanyuan.events.fulfillment.WorkOrderFailed;
import com.yuanyuan.events.fulfillment.WorkOrderNoShow;
import com.yuanyuan.events.fulfillment.WorkOrderReassigned;
import com.yuanyuan.events.fulfillment.WorkOrderScheduleOverdue;
import com.yuanyuan.events.fulfillment.WorkOrderScheduled;
import com.yuanyuan.events.fulfillment.WorkOrderVisitUpcoming;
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
 * 上门服务通知（专题“增值服务”：预约确认、上门前一天提醒、技师出发、技师改派、完工、待预约提醒、超期取消、爽约重约；迭代 6 切片 6A）。
 * 只发邮件（短信待 A2P 注册后按 ChannelProvider SPI 接入）；交易类消息，不含地址与电话，只带订单号、时段与工单链接。映射与模板见 V202612224406。去重靠发送日志的 requestId。
 */
@Component
@NoLockRetry
class ServiceMailListener {

    private static final Logger log = LoggerFactory.getLogger(ServiceMailListener.class);

    static final String SCHEDULED = "SERVICE_SCHEDULED";
    static final String RESCHEDULED = "SERVICE_RESCHEDULED";
    static final String UPCOMING = "SERVICE_VISIT_UPCOMING";
    static final String DISPATCHED = "SERVICE_DISPATCHED";
    static final String REASSIGNED = "SERVICE_REASSIGNED";
    static final String COMPLETED = "SERVICE_COMPLETED";
    static final String BOOK_REMINDER = "SERVICE_BOOK_REMINDER";
    static final String EXPIRED = "SERVICE_SCHEDULE_EXPIRED";
    static final String NO_SHOW = "SERVICE_NO_SHOW";
    static final String FAILED = "SERVICE_FAILED";
    static final String LICENSE_EXPIRING = "PROVIDER_LICENSE_EXPIRING";
    static final String PROVIDER_SUSPENDED = "PROVIDER_SUSPENDED";

    private final EventTemplateMappingMapper mappings;
    private final NotificationSendApi sender;
    private final RecipientResolver recipients;
    private final String buyerBaseUrl;
    private final String adminBaseUrl;
    private final String opsEmail;

    ServiceMailListener(
            EventTemplateMappingMapper mappings,
            NotificationSendApi sender,
            RecipientResolver recipients,
            @Value("${shop.buyer.base-url:http://localhost:8000}") String buyerBaseUrl,
            @Value("${shop.admin.base-url:http://localhost:8001}") String adminBaseUrl,
            @Value("${shop.notification.ops-email:}") String opsEmail) {
        this.mappings = mappings;
        this.sender = sender;
        this.recipients = recipients;
        this.buyerBaseUrl = buyerBaseUrl;
        this.adminBaseUrl = adminBaseUrl;
        this.opsEmail = opsEmail;
    }

    /** INCLUDED 服务（单价 0）没有钱可退，文案不能说退费（变更 iteration-5 #336）；旧事件 feePaid 为空按已付。 */
    static String refundSentence(Boolean feePaid) {
        return Boolean.FALSE.equals(feePaid)
                ? " This service was included with your item, so there is no fee to refund."
                : " The service fee will be refunded to your original payment method.";
    }

    static String refundClause(Boolean feePaid) {
        return Boolean.FALSE.equals(feePaid) ? "" : " and refund the service fee";
    }

    private Map<String, String> vars(String orderNo, String workOrderNo) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("orderNo", orderNo);
        v.put("serviceUrl", buyerBaseUrl + "/account/services/" + workOrderNo);
        return v;
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(WorkOrderScheduled e) {
        Map<String, String> v = vars(e.orderNo(), e.bizNo());
        v.put("date", String.valueOf(e.date()));
        v.put("window", e.windowCode());
        String t = e.reschedule() ? RESCHEDULED : SCHEDULED;
        send("WorkOrderScheduled", t, t + ":" + e.eventId(), e.buyerId(), v);
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(WorkOrderVisitUpcoming e) {
        Map<String, String> v = vars(e.orderNo(), e.bizNo());
        v.put("date", String.valueOf(e.date()));
        v.put("window", e.windowCode());
        send("WorkOrderVisitUpcoming", UPCOMING, UPCOMING + ":" + e.bizNo() + ":" + e.date(), e.buyerId(), v);
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(WorkOrderDispatched e) {
        send(
                "WorkOrderDispatched",
                DISPATCHED,
                DISPATCHED + ":" + e.bizNo() + ":" + e.providerId(),
                e.buyerId(),
                vars(e.orderNo(), e.bizNo()));
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(WorkOrderReassigned e) {
        send(
                "WorkOrderReassigned",
                REASSIGNED,
                REASSIGNED + ":" + e.eventId(),
                e.buyerId(),
                vars(e.orderNo(), e.bizNo()));
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(WorkOrderCompleted e) {
        send("WorkOrderCompleted", COMPLETED, COMPLETED + ":" + e.bizNo(), e.buyerId(), vars(e.orderNo(), e.bizNo()));
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(WorkOrderScheduleOverdue e) {
        Map<String, String> v = vars(e.orderNo(), e.bizNo());
        v.put("refundClause", refundClause(e.feePaid()));
        send("WorkOrderScheduleOverdue", BOOK_REMINDER, BOOK_REMINDER + ":" + e.eventId(), e.buyerId(), v);
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(WorkOrderCancelled e) {
        if ("SCHEDULE_EXPIRED".equals(e.cancelReason())) {
            Map<String, String> v = vars(e.orderNo(), e.bizNo());
            v.put("refundSentence", refundSentence(e.feePaid()));
            send("WorkOrderCancelled", EXPIRED, EXPIRED + ":" + e.bizNo(), e.buyerId(), v);
        }
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(WorkOrderNoShow e) {
        send(
                "WorkOrderNoShow",
                NO_SHOW,
                NO_SHOW + ":" + e.bizNo() + ":" + e.noShowCount(),
                e.buyerId(),
                vars(e.orderNo(), e.bizNo()));
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(WorkOrderFailed e) {
        Map<String, String> v = vars(e.orderNo(), e.bizNo());
        v.put("refundSentence", refundSentence(e.feePaid()));
        send("WorkOrderFailed", FAILED, FAILED + ":" + e.bizNo(), e.buyerId(), v);
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(ProviderLicenseExpiring e) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("providerId", String.valueOf(e.providerId()));
        v.put("licenseType", e.licenseType());
        v.put("validTo", String.valueOf(e.validTo()));
        v.put("adminUrl", adminBaseUrl + "/fulfillment/service-providers");
        ops("ProviderLicenseExpiring", LICENSE_EXPIRING, LICENSE_EXPIRING + ":" + e.bizNo() + ":" + e.validTo(), v);
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(ProviderSuspended e) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("providerId", String.valueOf(e.providerId()));
        v.put("reason", e.reason());
        v.put("affected", String.valueOf(e.affectedWorkOrders()));
        v.put("adminUrl", adminBaseUrl + "/fulfillment/work-orders");
        ops("ProviderSuspended", PROVIDER_SUSPENDED, PROVIDER_SUSPENDED + ":" + e.eventId(), v);
    }

    private void ops(String eventType, String template, String requestId, Map<String, String> v) {
        if (!mappings.templates(eventType, "OPS").contains(template)) {
            return;
        }
        if (opsEmail == null || opsEmail.isBlank()) {
            log.warn("ops mail skipped, shop.notification.ops-email not configured: template={}", template);
            return;
        }
        sender.sendForEvent(
                new NotificationSendApi.SendNowCommand(requestId, template, "EMAIL", "ADMIN", 0L, opsEmail, v));
    }

    private void send(String eventType, String template, String requestId, long buyerId, Map<String, String> vars) {
        if (buyerId <= 0 || !mappings.templates(eventType, "BUYER").contains(template)) {
            return;
        }
        Optional<RecipientResolver.Recipient> to = recipients.resolve(buyerId);
        if (to.isEmpty() || to.get().email() == null) {
            log.info("service mail skipped, no recipient: template={}", template);
            return;
        }
        sender.sendForEvent(new NotificationSendApi.SendNowCommand(
                requestId, template, "EMAIL", "BUYER", buyerId, to.get().email(), vars));
    }
}
