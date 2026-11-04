package com.yuanyuan.notification.application;

import com.yuanyuan.common.event.NoLockRetry;
import com.yuanyuan.events.cs.CompensationApproved;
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
 * 赔付通过通知（通知与统计 §2 CompensationApproved → 邮件、站内信；变更 iteration-5 #182）：赔付券在同一事务发放，事件提交时券已到账，文案说“已发放”
 * （COMPENSATION_COUPON_ISSUED）；人工打款说“已批准、财务安排打款”（COMPENSATION_APPROVED）。交易类（不受营销同意约束），不含营销内容；变量只有金额、赔付单号与链接。
 * 收件人经 RecipientResolver 按 userId 解析。映射与模板见 V202612224202。
 */
@Component
@NoLockRetry
class CompensationMailListener {

    private static final Logger log = LoggerFactory.getLogger(CompensationMailListener.class);
    static final String COUPON_TEMPLATE = "COMPENSATION_COUPON_ISSUED";
    static final String MANUAL_TEMPLATE = "COMPENSATION_APPROVED";

    private final EventTemplateMappingMapper mappings;
    private final NotificationSendApi sender;
    private final RecipientResolver recipients;
    private final String buyerBaseUrl;

    CompensationMailListener(
            EventTemplateMappingMapper mappings,
            NotificationSendApi sender,
            RecipientResolver recipients,
            @Value("${shop.buyer.base-url:http://localhost:8000}") String buyerBaseUrl) {
        this.mappings = mappings;
        this.sender = sender;
        this.recipients = recipients;
        this.buyerBaseUrl = buyerBaseUrl;
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(CompensationApproved e) {
        String template = template(e);
        if (e.userId() <= 0
                || !mappings.templates("CompensationApproved", "BUYER").contains(template)) {
            return;
        }
        Optional<RecipientResolver.Recipient> to = recipients.resolve(e.userId());
        if (to.isEmpty() || to.get().email() == null) {
            log.info("compensation mail skipped, no recipient: compensation={}", e.compensationNo());
            return;
        }
        Map<String, String> v = variables(e);
        if (COUPON_TEMPLATE.equals(template)) {
            v.put("couponsUrl", buyerBaseUrl + "/account/coupons");
        }
        sender.sendForEvent(new NotificationSendApi.SendNowCommand(
                template + ":" + e.compensationNo(),
                template,
                "EMAIL",
                "BUYER",
                e.userId(),
                to.get().email(),
                v));
    }

    static String template(CompensationApproved e) {
        return "COUPON".equals(e.payoutMethod()) ? COUPON_TEMPLATE : MANUAL_TEMPLATE;
    }

    /** 邮件与站内信共用的变量。 */
    static Map<String, String> variables(CompensationApproved e) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("amount", InboxListener.money(e.amount()));
        v.put("compensationNo", e.compensationNo());
        return v;
    }
}
