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
        String returnMethod)
        implements DomainEvent {}
