package com.yuanyuan.events.aftersale;

import com.yuanyuan.common.BizCoded;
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
 * @param releasedItemIds 本次迁移从售后单移除的行（拦截失败的行：全部失败时售后单关闭、itemIds 为空），交易据此把这些行的售后汇总按已退金额恢复；
 *     没有时为空列表（变更 cn-#69）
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
        String bizCode,
        List<Long> releasedItemIds)
        implements DomainEvent, BizCoded {
    /**
     * 业务身份缺失（A5 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI 计划“风险与应对”）；
     * 移除的行缺失（cn-#69 之前登记的事件）归一为空列表。
     */
    public AftersaleStatusChanged {
        bizCode = bizCode == null ? "" : bizCode;
        releasedItemIds = releasedItemIds == null ? List.of() : List.copyOf(releasedItemIds);
    }

    /** cn-#69 之前的签名：没有移除的行。 */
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
            String systemTrigger,
            String bizCode) {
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
                bizCode,
                List.of());
    }
}
