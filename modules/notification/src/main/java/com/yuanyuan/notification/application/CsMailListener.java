package com.yuanyuan.notification.application;

import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.cs.CaseCreated;
import com.yuanyuan.events.cs.CaseReplied;
import com.yuanyuan.events.cs.CaseResolved;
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

/**
 * 客服邮件（通知与统计 §2 客服行；变更 iteration-3 #125）：
 * <ul>
 *   <li>CS_CASE_RECEIVED：CaseCreated，买家请求方且非在线对话渠道（CHAT 由外部工具自己回执）</li>
 *   <li>CS_CASE_REPLIED：CaseReplied（客服对请求方可见的回复；内部备注不发事件），只说明有新回复并附工单链接，不含回复正文</li>
 *   <li>CS_CASE_RESOLVED：CaseResolved（含 7 天无回复自动关闭），附满意度评价入口；买家撤回不发</li>
 * </ul>
 * 收件人只取事件里的请求方 userId（经 RecipientResolver 解析），邮件变量只有工单号与链接，不会带出其他买家的信息。
 */
@Component
class CsMailListener {

    private static final Logger log = LoggerFactory.getLogger(CsMailListener.class);

    private final ConsumedEventGuard guard;
    private final EventTemplateMappingMapper mappings;
    private final NotificationSendApi sender;
    private final RecipientResolver recipients;
    private final String buyerBaseUrl;

    CsMailListener(
            ConsumedEventGuard guard,
            EventTemplateMappingMapper mappings,
            NotificationSendApi sender,
            RecipientResolver recipients,
            @Value("${shop.buyer.base-url:http://localhost:8000}") String buyerBaseUrl) {
        this.guard = guard;
        this.mappings = mappings;
        this.sender = sender;
        this.recipients = recipients;
        this.buyerBaseUrl = buyerBaseUrl;
    }

    @ApplicationModuleListener
    void on(CaseCreated e) {
        if (!"BUYER".equals(e.requesterType()) || "CHAT".equals(e.channel()) || e.requesterId() <= 0) {
            return;
        }
        if (!guard.firstTime(e.eventId(), "notification.caseCreated")) {
            return;
        }
        send("CaseCreated", "CS_CASE_RECEIVED", "CS_CASE_RECEIVED:" + e.caseNo(), e.requesterId(), e.caseNo());
    }

    @ApplicationModuleListener
    void on(CaseReplied e) {
        if (!"BUYER".equals(e.requesterType()) || e.requesterId() <= 0) {
            return;
        }
        if (!guard.firstTime(e.eventId(), "notification.caseReplied")) {
            return;
        }
        send("CaseReplied", "CS_CASE_REPLIED", "CS_CASE_REPLIED:" + e.caseEventId(), e.requesterId(), e.caseNo());
    }

    @ApplicationModuleListener
    void on(CaseResolved e) {
        if (!"BUYER".equals(e.requesterType()) || e.requesterId() <= 0 || "WITHDRAWN".equals(e.resolutionCode())) {
            return;
        }
        if (!guard.firstTime(e.eventId(), "notification.caseResolved")) {
            return;
        }
        send("CaseResolved", "CS_CASE_RESOLVED", "CS_CASE_RESOLVED:" + e.eventId(), e.requesterId(), e.caseNo());
    }

    private void send(String eventType, String template, String requestId, long buyerId, String caseNo) {
        if (!mappings.templates(eventType, "BUYER").contains(template)) {
            return;
        }
        Optional<RecipientResolver.Recipient> to = recipients.resolve(buyerId);
        if (to.isEmpty() || to.get().email() == null) {
            log.info("cs mail skipped, no recipient: template={}", template);
            return;
        }
        sender.sendNow(new NotificationSendApi.SendNowCommand(
                requestId, template, "EMAIL", "BUYER", buyerId, to.get().email(), variables(caseNo, buyerBaseUrl)));
    }

    static Map<String, String> variables(String caseNo, String baseUrl) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("caseNo", caseNo);
        v.put("caseUrl", baseUrl + "/account/cases/" + caseNo);
        return v;
    }
}
