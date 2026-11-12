package com.yuanyuan.notification.application;

import com.yuanyuan.common.event.NoLockRetry;
import com.yuanyuan.events.payment.RefundFailed;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;

/**
 * 退款失败运营邮件（通知 §2 收件角色运营，变更 iteration-5 #486，取代 #347 的推后）：支付只在退款进入失败终态时发 RefundFailed（退避重试在此之前），
 * 财务重试后再失败是新事件，所以 requestId 含事件号。只带单号、金额与失败码，不含卡信息。买家通知未做，见报告。
 */
@Component
@NoLockRetry
class RefundFailedMailListener {

    private static final Logger log = LoggerFactory.getLogger(RefundFailedMailListener.class);
    static final String TEMPLATE = "REFUND_FAILED";

    private final EventTemplateMappingMapper mappings;
    private final NotificationSendApi sender;
    private final String opsEmail;
    private final String adminBaseUrl;

    RefundFailedMailListener(
            EventTemplateMappingMapper mappings,
            NotificationSendApi sender,
            @Value("${shop.notification.ops-email:}") String opsEmail,
            @Value("${shop.admin.base-url:http://localhost:8001}") String adminBaseUrl) {
        this.mappings = mappings;
        this.sender = sender;
        this.opsEmail = opsEmail;
        this.adminBaseUrl = adminBaseUrl;
    }

    /**
     * 邮件里的后台链接（UAT E24，变更 iteration-5 #753）：RefundFailed 只在退款单进入失败终态时发出（含退款异常“标记失败”后），
     * 待办都在“支付与退款 · 运营”的退款单列表（重试或登记线下退款），直接筛到这张退款单；
     * 退款异常（成功后又失败、重发超限、渠道已退）不发此事件，在“退款异常”页处理。
     */
    static String adminPath(RefundFailed e) {
        return "/payment/ops?status=FAILED&keyword=" + URLEncoder.encode(e.refundNo(), StandardCharsets.UTF_8);
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(RefundFailed e) {
        if (!mappings.templates("RefundFailed", "OPS").contains(TEMPLATE)) {
            return;
        }
        if (opsEmail == null || opsEmail.isBlank()) {
            log.warn("ops mail skipped, shop.notification.ops-email not configured: template={}", TEMPLATE);
            return;
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("refundNo", e.refundNo());
        v.put("parentOrderNo", e.parentOrderNo() == null ? "" : e.parentOrderNo());
        v.put("amount", InboxListener.money(e.amount()));
        v.put("failCode", e.failCode() == null ? "" : e.failCode());
        v.put("nextStep", e.permanent() ? "the card or account is closed, refund offline" : "retry the refund");
        v.put("adminUrl", adminBaseUrl + adminPath(e));
        sender.sendForEvent(new NotificationSendApi.SendNowCommand(
                TEMPLATE + ":" + e.eventId(), TEMPLATE, "EMAIL", "ADMIN", 0L, opsEmail, v));
    }
}
