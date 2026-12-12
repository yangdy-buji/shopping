package com.yuanyuan.notification.application;

import com.yuanyuan.common.event.NoLockRetry;
import com.yuanyuan.events.promotion.CouponExpiring;
import com.yuanyuan.events.promotion.CouponIssued;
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
 * 赔付券退款补发邮件（切片 D2，变更 iteration-4 #407）：营销在部分退款时补发等额赔付券（CouponIssued，reason = REFUND_REISSUE）→
 * COUPON_REFUND_REISSUED：告诉买家退款里有一部分是店铺抵用金、已补发为新券，说明金额、有效期与使用方式。交易类（不受营销同意约束），
 * 不含营销内容。其他发券（领取、批量发放、客服赔付）不经这里，原有行为不变。映射与模板见 V202612223801；收件人经 RecipientResolver
 * 按 userId 解析，变量不含个人信息。
 */
@Component
@NoLockRetry
class CouponMailListener {

    private static final Logger log = LoggerFactory.getLogger(CouponMailListener.class);
    static final String TEMPLATE = "COUPON_REFUND_REISSUED";
    static final String NOTICE = "COUPON_NOTICE";
    /** 赔付与退款补发的券：买家应得的钱，到期提醒是交易类（变更 iteration-5 #552，修正 #485）。 */
    static final String NOTICE_SERVICE = "COUPON_NOTICE_SERVICE";

    private final EventTemplateMappingMapper mappings;
    private final NotificationSendApi sender;
    private final RecipientResolver recipients;
    private final String buyerBaseUrl;

    CouponMailListener(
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
    void on(CouponIssued e) {
        if (!CouponIssued.REFUND_REISSUE.equals(e.reason()) || e.buyerId() <= 0) {
            return;
        }
        if (!mappings.templates("CouponIssued", "BUYER").contains(TEMPLATE)) {
            return;
        }
        Optional<RecipientResolver.Recipient> to = recipients.resolve(e.buyerId());
        if (to.isEmpty() || to.get().email() == null) {
            log.info("coupon reissue mail skipped, no recipient: coupon={}", e.couponId());
            return;
        }
        Map<String, String> v = variables(e);
        v.put("couponsUrl", buyerBaseUrl + "/account/coupons");
        sender.sendForEvent(new NotificationSendApi.SendNowCommand(
                TEMPLATE + ":" + e.couponId(),
                TEMPLATE,
                "EMAIL",
                "BUYER",
                e.buyerId(),
                to.get().email(),
                v));
    }

    /**
     * 到期提醒邮件（变更 iteration-5 #485，取代 #347 的推后）：COUPON_NOTICE 归 MARKETING，要营销同意、不在抑制名单、有实体地址，带页脚与一键退订——
     * 这些都由 SendPolicy 统一判定，被拦时发送日志记 SUPPRESSED，不抛异常。站内信不受影响（InboxListener，偏好 MARKETING_INBOX）。
     */
    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(CouponExpiring e) {
        // 赔付券（含退款补发）按交易类发，不经营销同意；营销券仍走 SendPolicy 的同意闸门
        String template = "COMPENSATION".equals(e.source()) ? NOTICE_SERVICE : NOTICE;
        if (e.buyerId() <= 0 || !mappings.templates("CouponExpiring", "BUYER").contains(template)) {
            return;
        }
        Optional<RecipientResolver.Recipient> to = recipients.resolve(e.buyerId());
        if (to.isEmpty() || to.get().email() == null) {
            log.info("coupon notice mail skipped, no recipient: coupon={}", e.couponId());
            return;
        }
        Map<String, String> v = new LinkedHashMap<>();
        v.put("couponName", e.name() == null || e.name().isBlank() ? "Your coupon" : e.name());
        v.put("validTo", e.validTo() == null ? "" : InboxListener.date(e.validTo()));
        v.put("couponsUrl", buyerBaseUrl + "/account/coupons");
        sender.sendForEvent(new NotificationSendApi.SendNowCommand(
                template + ":" + e.couponId(),
                template,
                "EMAIL",
                "BUYER",
                e.buyerId(),
                to.get().email(),
                v));
    }

    /** 邮件与站内信共用的变量：金额、有效期（站点业务日日期）、售后单号。 */
    static Map<String, String> variables(CouponIssued e) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("amount", InboxListener.money(e.faceValue()));
        v.put("validTo", e.validTo() == null ? "" : InboxListener.date(e.validTo()));
        v.put("aftersaleNo", e.refNo() == null ? "" : e.refNo());
        return v;
    }
}
