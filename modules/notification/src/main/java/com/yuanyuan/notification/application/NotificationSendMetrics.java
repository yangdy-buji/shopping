package com.yuanyuan.notification.application;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 发送失败指标 shop_notification_send_failed_total{reason}（告警 shop-notification-send-failed）。
 * 启动时预注册为 0：Prometheus 的 increase() 看不到从无到 1 的第一次递增。不含模板与收件人标签。
 */
@Component
class NotificationSendMetrics {

    enum Reason {
        /** 重试次数用尽或载荷过期（事件路径与同步路径）。 */
        RETRY_EXHAUSTED("retry_exhausted"),
        /** 一次性内容（验证码）遇到渠道临时故障。 */
        SYNC_TEMPORARY("sync_temporary"),
        /** 卡在 PENDING 超过重试窗口，由任务收尾。 */
        STALE_PENDING("stale_pending"),
        /** 映射条件解析失败（按通过发送）：只可能是手改库，要被看到。 */
        INVALID_CONDITION("invalid_condition");

        final String tag;

        Reason(String tag) {
            this.tag = tag;
        }
    }

    static final Reason RETRY_EXHAUSTED = Reason.RETRY_EXHAUSTED;
    static final Reason SYNC_TEMPORARY = Reason.SYNC_TEMPORARY;
    static final Reason STALE_PENDING = Reason.STALE_PENDING;
    static final Reason INVALID_CONDITION = Reason.INVALID_CONDITION;

    private final Map<Reason, Counter> counters = new EnumMap<>(Reason.class);

    @Autowired
    NotificationSendMetrics(ObjectProvider<MeterRegistry> registry) {
        this(registry.getIfAvailable());
    }

    NotificationSendMetrics(MeterRegistry registry) {
        if (registry != null) {
            for (Reason r : List.of(Reason.values())) {
                counters.put(
                        r,
                        Counter.builder("shop.notification.send.failed")
                                .description("Notifications that ended without being sent")
                                .tag("reason", r.tag)
                                .register(registry));
            }
        }
    }

    static NotificationSendMetrics noop() {
        return new NotificationSendMetrics((MeterRegistry) null);
    }

    void failed(Reason reason) {
        failed(reason, 1);
    }

    void failed(Reason reason, int count) {
        Counter c = counters.get(reason);
        if (c != null) {
            c.increment(count);
        }
    }
}
