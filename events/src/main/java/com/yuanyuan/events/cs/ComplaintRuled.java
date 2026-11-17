package com.yuanyuan.events.cs;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.List;

/**
 * 投诉判定：notification、report；二期 settlement（建议罚款）、merchant（商家考核）。bizNo = caseNo。
 *
 * @param ruling SUPPORT_COMPLAINANT / REJECT
 * @param suggestedPenalty 二期，可空
 * @param bizCode 关联订单的业务身份编码（如 self.vsmall.2c；平台 SPI 计划 A6，变更 platform-spi #52）；与订单无关为空串。A6 之前登记的事件反序列化为空串
 */
public record ComplaintRuled(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String caseNo,
        long sellerId,
        Long offerId,
        String ruling,
        List<Disposition> dispositions,
        Money suggestedPenalty,
        String bizCode)
        implements DomainEvent {

    /** 旧格式（A6 之前未带 bizCode）的事件反序列化时缺失的业务身份按空串处理，不抛异常。 */
    public ComplaintRuled {
        bizCode = bizCode == null ? "" : bizCode;
    }

    /** A6 之前的签名（bizCode 为空串）：过渡用，只给其他模块的测试；客服模块发事件一律传真实业务身份。A7 删除。 */
    public ComplaintRuled(
            String eventId,
            String bizNo,
            Instant occurredAt,
            String caseNo,
            long sellerId,
            Long offerId,
            String ruling,
            List<Disposition> dispositions,
            Money suggestedPenalty) {
        this(eventId, bizNo, occurredAt, caseNo, sellerId, offerId, ruling, dispositions, suggestedPenalty, "");
    }
}
