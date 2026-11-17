package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.model.FulfillmentType;
import java.time.Instant;
import java.util.List;

/**
 * 虚拟子单交付完成（服务券全部发券、数字凭证全部发放；迭代 5 切片 5A，变更 iteration-5 #3）。bizNo = orderNo。
 * 订阅：trade（WAIT_SHIP → SHIPPED，凭证子单设 auto_complete_at = 发放 + N 天）、notification（发券 / 凭证邮件，只带“查看”链接，不含券码与凭证）。
 * 实物子单仍以 OrderShipped 推进，不发本事件。
 *
 * @param units 发放的券张数或凭证份数
 * @param validTo 服务券最早到期时间（凭证为空）
 * @param lines 交付的商品行（切片 5B 追加，评价资格用，变更 iteration-5 #34；发布登记里的旧事件为空）
 */
public record FulfillmentSucceeded(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String fulfillmentNo,
        String orderNo,
        String parentOrderNo,
        long buyerId,
        long sellerId,
        int periodNo,
        FulfillmentType type,
        Instant fulfilledAt,
        int units,
        Instant validTo,
        List<Line> lines,
        String bizCode)
        implements DomainEvent {

    /** 业务身份缺失（A5 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI 计划“风险与应对”）。 */
    public FulfillmentSucceeded {
        bizCode = bizCode == null ? "" : bizCode;
    }

    /** A5 之前的签名（bizCode 为空串）：过渡用，只给其他模块的测试；本模块发事件一律传单据上的业务身份。A7 删除。 */
    public FulfillmentSucceeded(
            String eventId,
            String bizNo,
            Instant occurredAt,
            String fulfillmentNo,
            String orderNo,
            String parentOrderNo,
            long buyerId,
            long sellerId,
            int periodNo,
            FulfillmentType type,
            Instant fulfilledAt,
            int units,
            Instant validTo,
            List<Line> lines) {
        this(
                eventId,
                bizNo,
                occurredAt,
                fulfillmentNo,
                orderNo,
                parentOrderNo,
                buyerId,
                sellerId,
                periodNo,
                type,
                fulfilledAt,
                units,
                validTo,
                lines,
                "");
    }

    /** @param payAmount 行实付，评价的激励判定用（实付为 0 视为免费获得） */
    public record Line(long itemId, long offerId, long productId, String title, Money payAmount) {}
}
