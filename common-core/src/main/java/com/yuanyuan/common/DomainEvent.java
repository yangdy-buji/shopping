package com.yuanyuan.common;

import java.time.Instant;
import java.util.UUID;

/**
 * 领域事件。实现为 record，放在发布模块的 {@code api.event} 包；事件名以专题“系统交互”§5 事件目录为准。
 *
 * <p>发布方在业务事务内调用 ApplicationEventPublisher，Spring Modulith 事件发布登记与业务同事务落库；
 * 监听器用 {@code @ApplicationModuleListener}，并按 eventId 幂等（{@code ConsumedEventGuard}）。
 * 负载不得含明文个人信息（邮箱、电话、地址、卡信息），只放业务单号与 id。
 */
public interface DomainEvent {

    /** 全局唯一，消费方去重。 */
    String eventId();

    /** 业务单号；二期外部化到消息队列时作为消息 key，保证同一单据有序。 */
    String bizNo();

    Instant occurredAt();

    /** 生成事件 id（UUID v7 风格，按时间趋势递增，便于排查）。 */
    static String newEventId() {
        return EventIds.next();
    }

    /** 事件 id 生成器：UUID v7（RFC 9562）。 */
    final class EventIds {
        private static final java.security.SecureRandom RANDOM = new java.security.SecureRandom();

        private EventIds() {}

        static String next() {
            long ms = System.currentTimeMillis();
            long randA = RANDOM.nextInt(1 << 12);
            long randB = RANDOM.nextLong();
            long msb = (ms << 16) | (0x7L << 12) | randA;
            long lsb = (randB & 0x3FFFFFFFFFFFFFFFL) | 0x8000000000000000L;
            return new UUID(msb, lsb).toString();
        }
    }
}
