package com.yuanyuan.events.aftersale;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 每次状态变化都发：通知据此发消息（需 userId、type、退货方式等，变更 #26）；交易更新行 aftersale_status；客服在进入 / 离开 INTERVENING 时建或结 DISPUTE_LINK 工单（二期）。
 * 自动完成暂停以售后同步调用 pauseAutoComplete 为准，不依赖本事件。bizNo = aftersaleNo。
 *
 * @param from AftersaleStatus 名称，创建时为空
 * @param returnMethod 进入 WAIT_BUYER_RETURN 时非空
 * @param inspectResult 由到仓验收引起的迁移带验收结果（MISMATCH 计入用户退款滥用记录；切片 3 追加，变更 iteration-3 #84），否则为空
 * @param systemTrigger SYSTEM 发起时的来源，否则为空（丢件等系统单的 WAIT_SELLER_AUDIT 不是“审核中”，站内信另发选择通知；变更 iteration-5 #321）
 */
public record AftersaleStatusChanged(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String aftersaleNo,
        String orderNo,
        long userId,
        long sellerId,
        String type,
        String from,
        String to,
        List<Long> itemIds,
        Instant nodeDeadlineAt,
        String returnMethod,
        String inspectResult,
        String systemTrigger,
        String bizCode)
        implements DomainEvent {
    /** 业务身份缺失（A5 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI 计划“风险与应对”）。 */
    public AftersaleStatusChanged {
        bizCode = bizCode == null ? "" : bizCode;
    }

    /** A5 之前的签名（bizCode 为空串）：过渡用，只给其他模块的测试；本模块发事件一律传单据上的业务身份。A7 删除。 */
    public AftersaleStatusChanged(
            String eventId,
            String bizNo,
            Instant occurredAt,
            String aftersaleNo,
            String orderNo,
            long userId,
            long sellerId,
            String type,
            String from,
            String to,
            List<Long> itemIds,
            Instant nodeDeadlineAt,
            String returnMethod,
            String inspectResult,
            String systemTrigger) {
        this(
                eventId,
                bizNo,
                occurredAt,
                aftersaleNo,
                orderNo,
                userId,
                sellerId,
                type,
                from,
                to,
                itemIds,
                nodeDeadlineAt,
                returnMethod,
                inspectResult,
                systemTrigger,
                "");
    }
}
