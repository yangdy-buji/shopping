package com.yuanyuan.spi.payment;

import java.util.List;

/**
 * 补拉结果。
 *
 * @param truncated 超过翻页上限被截断（丢掉的是窗口里最早的那批事件）；平台据此记 {@code shop_payment_event_backfill_truncated_total} 并告警
 */
public record EventPage(List<PaymentEvent> events, boolean truncated) {

    public EventPage {
        events = events == null ? List.of() : List.copyOf(events);
    }
}
