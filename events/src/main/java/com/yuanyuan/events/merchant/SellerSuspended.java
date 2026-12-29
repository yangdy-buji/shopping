package com.yuanyuan.events.merchant;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 商家因资料逾期没确认被系统暂停（iteration-5 #1069）；运营手动暂停不发，由后台在同一事务里下架。订阅：商品（下架全部在售商品）、通知（告知店长）。
 * bizNo = 商家 id。
 */
public record SellerSuspended(String eventId, String bizNo, Instant occurredAt, long sellerId, String sellerName)
        implements DomainEvent {}
