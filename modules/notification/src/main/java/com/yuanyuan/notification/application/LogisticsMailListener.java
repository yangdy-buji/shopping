package com.yuanyuan.notification.application;

import com.yuanyuan.common.event.NoLockRetry;
import com.yuanyuan.events.fulfillment.LogisticsException;
import com.yuanyuan.events.fulfillment.TrackingNotActivated;
import com.yuanyuan.events.payment.PayFailed;
import com.yuanyuan.events.payment.PaymentActionRequired;
import com.yuanyuan.events.promotion.BudgetAlert;
import com.yuanyuan.events.trade.OrderAddressChanged;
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
 * 物流、订单变更与支付待验证邮件（通知与统计 §2；验收修复 B，变更 iteration-5 #321、#323、#335、#343）：
 * <ul>
 *   <li>LogisticsException → LOGISTICS_ISSUE：同一包裹只发一次（轨迹异常可能反复）
 *   <li>TrackingNotActivated（只有 SUSPECTED_FAKE，买家才有免审退款）→ TRACKING_NOT_ACTIVATED，带“未收到”入口
 *   <li>OrderAddressChanged → ORDER_ADDRESS_CHANGED：只写州与邮编前 3 位。账号被盗改地址时这是买家唯一的发现途径
 *   <li>PayFailed（AUTH_REQUIRED）→ PAYMENT_ACTION_REQUIRED：同一父单只发一次
 *   <li>BudgetAlert → 运营邮件 PROMOTION_ALERT：100% 时活动已自动暂停
 * </ul>
 * 邮件不含地址明细、姓名、卡信息。映射与模板见 V202612225101。去重靠发送日志的 requestId。
 */
@Component
@NoLockRetry
class LogisticsMailListener {

    private static final Logger log = LoggerFactory.getLogger(LogisticsMailListener.class);

    static final String LOGISTICS_ISSUE = "LOGISTICS_ISSUE";
    static final String TRACKING_NOT_ACTIVATED = "TRACKING_NOT_ACTIVATED";
    static final String SUSPECTED_FAKE = "SUSPECTED_FAKE";
    static final String ORDER_ADDRESS_CHANGED = "ORDER_ADDRESS_CHANGED";
    static final String PAYMENT_ACTION_REQUIRED = "PAYMENT_ACTION_REQUIRED";
    static final String AUTH_REQUIRED = "AUTH_REQUIRED";
    static final String PROMOTION_ALERT = "PROMOTION_ALERT";

    private final EventTemplateMappingMapper mappings;
    private final NotificationSendApi sender;
    private final RecipientResolver recipients;
    private final String buyerBaseUrl;
    private final String adminBaseUrl;
    private final String opsEmail;

    LogisticsMailListener(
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

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(LogisticsException e) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("orderNo", e.orderNo());
        v.put("orderUrl", buyerBaseUrl + "/orders/" + e.orderNo());
        send("LogisticsException", LOGISTICS_ISSUE, LOGISTICS_ISSUE + ":" + e.packageNo(), e.buyerId(), v);
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(TrackingNotActivated e) {
        if (!SUSPECTED_FAKE.equals(e.stage())) {
            return;
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("orderNo", e.orderNo());
        v.put("refundUrl", buyerBaseUrl + "/orders/" + e.orderNo() + "/not-received");
        send(
                "TrackingNotActivated",
                TRACKING_NOT_ACTIVATED,
                TRACKING_NOT_ACTIVATED + ":" + e.deliveryNo(),
                e.buyerId(),
                v);
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(OrderAddressChanged e) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("parentOrderNo", e.bizNo());
        v.put("newState", e.newState() == null ? "" : e.newState());
        v.put("newZip3", e.newZip3() == null ? "" : e.newZip3());
        v.put("orderUrl", buyerBaseUrl + "/orders/" + firstOrder(e));
        send("OrderAddressChanged", ORDER_ADDRESS_CHANGED, ORDER_ADDRESS_CHANGED + ":" + e.changeNo(), e.userId(), v);
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(PayFailed e) {
        if (!AUTH_REQUIRED.equals(e.failReason()) || e.offSession()) {
            return;
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("parentOrderNo", e.parentOrderNo());
        v.put("payUrl", buyerBaseUrl + "/pay?parent=" + e.parentOrderNo());
        send("PayFailed", PAYMENT_ACTION_REQUIRED, PAYMENT_ACTION_REQUIRED + ":" + e.parentOrderNo(), e.userId(), v);
    }

    /** 买家离开了 3DS 页面，支付单还等着（兜底查询发现）：与 PayFailed 同一封，按父单去重。 */
    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(PaymentActionRequired e) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("parentOrderNo", e.parentOrderNo());
        v.put("payUrl", buyerBaseUrl + "/pay?parent=" + e.parentOrderNo());
        send(
                "PaymentActionRequired",
                PAYMENT_ACTION_REQUIRED,
                PAYMENT_ACTION_REQUIRED + ":" + e.parentOrderNo(),
                e.userId(),
                v);
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(BudgetAlert e) {
        if (!mappings.templates("BudgetAlert", "OPS").contains(PROMOTION_ALERT)) {
            return;
        }
        if (opsEmail == null || opsEmail.isBlank()) {
            log.warn("ops mail skipped, shop.notification.ops-email not configured: template={}", PROMOTION_ALERT);
            return;
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("refType", e.refType());
        v.put("refId", String.valueOf(e.refId()));
        v.put("percent", String.valueOf(e.percent()));
        v.put("used", InboxListener.money(e.used()));
        v.put("budget", InboxListener.money(e.budget()));
        v.put(
                "consequence",
                e.percent() >= 100
                        ? "The budget is used up, so it stopped automatically. Raise the budget to resume it."
                        : "It will stop automatically when the budget is used up.");
        v.put("adminUrl", adminBaseUrl + "/promotion");
        sender.sendForEvent(new NotificationSendApi.SendNowCommand(
                PROMOTION_ALERT + ":" + e.eventId(), PROMOTION_ALERT, "EMAIL", "ADMIN", 0L, opsEmail, v));
    }

    private static String firstOrder(OrderAddressChanged e) {
        return e.orderNos() == null || e.orderNos().isEmpty()
                ? ""
                : e.orderNos().get(0);
    }

    private void send(String eventType, String template, String requestId, long userId, Map<String, String> v) {
        if (userId <= 0 || !mappings.templates(eventType, "BUYER").contains(template)) {
            return;
        }
        Optional<RecipientResolver.Recipient> to = recipients.resolve(userId);
        if (to.isEmpty() || to.get().email() == null) {
            log.info("mail skipped, no recipient: template={}", template);
            return;
        }
        sender.sendForEvent(new NotificationSendApi.SendNowCommand(
                requestId, template, "EMAIL", "BUYER", userId, to.get().email(), v));
    }
}
