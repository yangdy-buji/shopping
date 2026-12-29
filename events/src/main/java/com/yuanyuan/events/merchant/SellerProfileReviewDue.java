package com.yuanyuan.events.merchant;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.time.LocalDate;

/**
 * 商家资料快到或已到复核期（iteration-5 #1069），每轮提醒两次。订阅：通知（发给店长）。bizNo = 商家 id。
 *
 * @param dueOn 应确认的日期；@param suspendOn 仍不确认就暂停经营的日期（站点业务时区）
 */
public record SellerProfileReviewDue(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long sellerId,
        String sellerName,
        LocalDate dueOn,
        LocalDate suspendOn)
        implements DomainEvent {}
