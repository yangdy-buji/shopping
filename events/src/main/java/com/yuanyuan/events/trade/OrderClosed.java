package com.yuanyuan.events.trade;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 子单关闭（trade-events，每个子单一条）。订阅：promotion（释放券、名额、预算）、payment（兜底关闭支付单）、fulfillment（已付关闭时拦截未出库，迭代 3）、
 * user（风控关单次数计数）、notification（ORDER_CLOSED 站内信）。bizNo = orderNo。
 * 库存释放不经事件：关单在同一事务内同步调用 StockApi.unlock。
 *
 * @param reason CloseReason 名称（BUYER_CANCEL / PAY_TIMEOUT / OPS_CLOSE / ...）
 * @param lines 订单行（事件目录要求，设计 record 缺，变更 #27）
 * @param bizCode 子单的业务身份编码（trade_order.biz_code，如 self.vsmall.2c；平台 SPI 计划 A3）。A3 之前登记的事件反序列化为空串
 */
public record OrderClosed(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String parentOrderNo,
        long userId,
        long sellerId,
        String reason,
        boolean wasPaid,
        List<OrderLineBrief> lines,
        String bizCode)
        implements DomainEvent {

    /** 旧格式（A3 之前未带 bizCode）的事件反序列化时缺失的业务身份按空串处理，不抛异常（平台 SPI 计划“风险与应对”）。 */
    public OrderClosed {
        bizCode = bizCode == null ? "" : bizCode;
    }

    /** A3 之前的签名（bizCode 为空串）：过渡用，只给其他模块的测试；交易模块发事件一律传真实业务身份。A7 删除。 */
    public OrderClosed(
            String eventId,
            String bizNo,
            Instant occurredAt,
            String parentOrderNo,
            long userId,
            long sellerId,
            String reason,
            boolean wasPaid,
            List<OrderLineBrief> lines) {
        this(eventId, bizNo, occurredAt, parentOrderNo, userId, sellerId, reason, wasPaid, lines, "");
    }
}
