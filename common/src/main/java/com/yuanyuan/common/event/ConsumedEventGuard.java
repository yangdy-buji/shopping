package com.yuanyuan.common.event;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 监听器幂等：同一事件对同一消费者只处理一次（consumed_event 表，总纲 §11“事件”）。
 *
 * <p>必须在监听器的业务事务内调用（{@code @ApplicationModuleListener} 自带新事务）：
 *
 * <pre>{@code
 * @ApplicationModuleListener
 * void on(OrderPaid event) {
 *     if (!guard.firstTime(event.eventId(), "fulfillment.createDelivery")) return;
 *     ... // 业务写入，与 consumed_event 同成同败
 * }
 * }</pre>
 */
public class ConsumedEventGuard {

    private final JdbcClient jdbc;

    public ConsumedEventGuard(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 登记消费记录。
     *
     * @return true 表示首次消费，应继续处理；false 表示已处理过，直接返回
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean firstTime(String eventId, String consumer) {
        if (consumer.length() > 64) {
            throw new IllegalArgumentException("consumer must be <= 64 chars");
        }
        try {
            jdbc.sql("INSERT INTO consumed_event (event_id, consumer, consumed_at) VALUES (?, ?, UTC_TIMESTAMP(3))")
                    .params(eventId, consumer)
                    .update();
            return true;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }
}
