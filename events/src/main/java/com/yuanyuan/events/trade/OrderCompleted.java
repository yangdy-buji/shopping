package com.yuanyuan.events.trade;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.model.DeliveryBy;
import java.time.Instant;
import java.util.List;

/**
 * 子单内部完成（签收 + N 天、承诺送达上限 + 缓冲或运营代完成）：评价资格、搜索销量、report、settlement（二期放款时点）。bizNo = orderNo。
 *
 * @param completeType CompleteType 名称；自提逾期未取结案的为 {@link #UNCOLLECTED}（货没有交给买家，cn-#149）
 * @param deliveryBy 虚拟子单为空
 * @param deliveredAt 无签收轨迹为空
 * @param bizCode 子单的业务身份编码（trade_order.biz_code，如 self.vsmall.2c；平台 SPI 计划 A3）。A3 之前登记的事件反序列化为空串
 */
public record OrderCompleted(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String parentOrderNo,
        long userId,
        long sellerId,
        String completeType,
        Instant completedAt,
        DeliveryBy deliveryBy,
        Instant deliveredAt,
        List<OrderLineBrief> lines,
        String bizCode)
        implements DomainEvent, BizCoded {

    public static final String UNCOLLECTED = "UNCOLLECTED";

    /** 旧格式（A3 之前未带 bizCode）的事件反序列化时缺失的业务身份按空串处理，不抛异常（平台 SPI 计划“风险与应对”）。 */
    public OrderCompleted {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
