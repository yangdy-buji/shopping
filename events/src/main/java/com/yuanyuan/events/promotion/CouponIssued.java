package com.yuanyuan.events.promotion;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.time.Instant;

/**
 * 发券（领取、发放、兑换码、赔付券）：通知按 sendNotice 与营销同意发邮件，券面信息为邮件补充（变更 #27）。bizNo = couponId。
 *
 * @param source CouponSource 名称
 * @param purpose MARKETING / COMPENSATION
 * @param faceValue PERCENT_OFF 为空
 * @param reason 发券原因（切片 D2 追加，变更 iteration-4 #407）：{@link #REFUND_REISSUE} = 赔付券部分退款补发；其他发券为空
 * @param refNo reason 的关联单号：REFUND_REISSUE 时为售后单号；其他为空
 */
public record CouponIssued(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long couponId,
        long templateId,
        long buyerId,
        String source,
        String purpose,
        String name,
        Money faceValue,
        BigDecimal percentOff,
        Money threshold,
        Instant validTo,
        boolean sendNotice,
        String reason,
        String refNo)
        implements DomainEvent {

    /** 赔付券部分退款补发（营销 onRefund，批次 REISSUE:{售后单号}:{原券 id}）：通知发退款场景专用的交易类模板。 */
    public static final String REFUND_REISSUE = "REFUND_REISSUE";

    /** 切片 D2 之前的构造器（无发券原因），保持源码兼容。 */
    public CouponIssued(
            String eventId,
            String bizNo,
            Instant occurredAt,
            long couponId,
            long templateId,
            long buyerId,
            String source,
            String purpose,
            String name,
            Money faceValue,
            BigDecimal percentOff,
            Money threshold,
            Instant validTo,
            boolean sendNotice) {
        this(
                eventId,
                bizNo,
                occurredAt,
                couponId,
                templateId,
                buyerId,
                source,
                purpose,
                name,
                faceValue,
                percentOff,
                threshold,
                validTo,
                sendNotice,
                null,
                null);
    }
}
