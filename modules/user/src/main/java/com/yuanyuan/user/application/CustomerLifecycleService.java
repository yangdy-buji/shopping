package com.yuanyuan.user.application;

import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.user.api.CustomerLifecycleApi;
import com.yuanyuan.user.api.CustomerStage;
import com.yuanyuan.user.infrastructure.CustomerLifecycleMapper;
import com.yuanyuan.user.infrastructure.CustomerLifecycleRow;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Service;

/**
 * 买家生命周期最小实现（迭代 3 #29 协调人决定，变更 iteration-3 #67）：订阅 OrderPaid，NEW / DORMANT 收到即转 ACTIVE 并记首单时间；
 * 查询无记录按 NEW 返回。首单口径以交易事件给出的 isFirstPaidOrder 为准，本模块不自行计数。沉睡扫描（ACTIVE → DORMANT）
 * 与 CustomerLifecycleChanged 事件随后续迭代（营销按调用实时读取，不缓存，故暂不需要失效事件）。
 */
@Service
public class CustomerLifecycleService implements CustomerLifecycleApi {

    private final CustomerLifecycleMapper lifecycle;
    private final ConsumedEventGuard guard;
    private final Clock clock;

    CustomerLifecycleService(CustomerLifecycleMapper lifecycle, ConsumedEventGuard guard, Clock clock) {
        this.lifecycle = lifecycle;
        this.guard = guard;
        this.clock = clock;
    }

    @Override
    public CustomerLifecycleView get(long userId) {
        return batchGet(List.of(userId)).get(userId);
    }

    @Override
    public Map<Long, CustomerLifecycleView> batchGet(Collection<Long> userIds) {
        Map<Long, CustomerLifecycleView> out = new LinkedHashMap<>();
        if (userIds == null || userIds.isEmpty()) {
            return out;
        }
        Map<Long, CustomerLifecycleRow> rows = new LinkedHashMap<>();
        lifecycle.find(userIds).forEach(r -> rows.put(r.userId, r));
        for (Long id : userIds) {
            CustomerLifecycleRow r = rows.get(id);
            out.put(
                    id,
                    r == null
                            ? new CustomerLifecycleView(id, CustomerStage.NEW, null, null, 0)
                            : new CustomerLifecycleView(
                                    id,
                                    CustomerStage.valueOf(r.stage),
                                    instant(r.firstPaidAt),
                                    instant(r.lastPaidAt),
                                    r.paidOrderCount == null ? 0 : r.paidOrderCount));
        }
        return out;
    }

    @ApplicationModuleListener
    void on(OrderPaid event) {
        if (!guard.firstTime(event.eventId(), "user.lifecycle")) {
            return;
        }
        LocalDateTime now = ldt(clock.instant());
        Instant paid = event.paidAt() == null ? event.occurredAt() : event.paidAt();
        lifecycle.paid(
                event.userId(),
                event.parentOrderNo(),
                event.isFirstPaidOrder(),
                ldt(paid),
                Math.max(event.buyerPaidOrderCount(), 1),
                now);
    }

    private static LocalDateTime ldt(Instant i) {
        return LocalDateTime.ofInstant(i.truncatedTo(ChronoUnit.MILLIS), ZoneOffset.UTC);
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }
}
