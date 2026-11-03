package com.yuanyuan.web.admin.dashboard;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.todo.TodoCountApi;
import com.yuanyuan.common.todo.TodoScope;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** 待办聚合（变更 iteration-4 #386）：并行、缓存 30 秒、失败或超时只降级该来源且不缓存、目录与权限过滤。 */
class TodoAggregatorTest {

    static final class Source implements TodoCountApi {
        final Set<String> types;
        final AtomicInteger calls = new AtomicInteger();
        volatile long sleepMs;
        volatile boolean fail;

        Source(String... types) {
            this.types = Set.of(types);
        }

        @Override
        public Set<String> types() {
            return types;
        }

        @Override
        public Map<String, Long> countTodo(TodoScope scope, Long sellerId, List<String> requested) {
            calls.incrementAndGet();
            if (fail) {
                throw new IllegalStateException("db down");
            }
            if (sleepMs > 0) {
                try {
                    Thread.sleep(sleepMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            Map<String, Long> out = new java.util.HashMap<>();
            requested(requested).forEach(t -> out.put(t, (long) t.length()));
            return out;
        }
    }

    @Test
    void aggregatesCachesAndDegradesPerSource() {
        Source a = new Source("LABEL_FAILED", "WAIT_OUTBOUND");
        Source b = new Source("STOCK_LOW");
        TodoAggregator agg = new TodoAggregator(List.of(a, b), Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
        Map<String, Long> first = agg.counts(TodoScope.OPS, 1L, Set.of("LABEL_FAILED", "STOCK_LOW", "UNKNOWN"));
        assertThat(first)
                .containsEntry("LABEL_FAILED", 12L)
                .containsEntry("STOCK_LOW", 9L)
                .doesNotContainKey("UNKNOWN");
        agg.counts(TodoScope.OPS, 1L, Set.of("WAIT_OUTBOUND"));
        assertThat(a.calls.get()).isEqualTo(1); // 30 秒内命中缓存

        agg.evictAll();
        b.fail = true;
        Map<String, Long> degraded = agg.counts(TodoScope.OPS, 1L, Set.of("LABEL_FAILED", "STOCK_LOW"));
        assertThat(degraded).containsEntry("LABEL_FAILED", 12L).containsEntry("STOCK_LOW", null);
        b.fail = false;
        assertThat(agg.counts(TodoScope.OPS, 1L, Set.of("STOCK_LOW"))).containsEntry("STOCK_LOW", 9L); // 失败不缓存

        agg.evictAll();
        a.sleepMs = TodoAggregator.TIMEOUT.toMillis() + 500;
        Map<String, Long> slow = agg.counts(TodoScope.OPS, 1L, Set.of("LABEL_FAILED", "STOCK_LOW"));
        assertThat(slow).containsEntry("LABEL_FAILED", null).containsEntry("STOCK_LOW", 9L);
        agg.destroy();
    }

    @Test
    void catalogTypesAreUniqueAndHavePermissionsAndLinks() {
        Set<String> seen = new HashSet<>();
        for (TodoCatalog.Entry e : TodoCatalog.ENTRIES) {
            assertThat(seen.add(e.type())).as(e.type()).isTrue();
            assertThat(e.permissions()).isNotEmpty();
            assertThat(e.link()).startsWith("/");
            assertThat(e.group()).isIn("OPS", "WAREHOUSE", "CS", "FINANCE", "ADMIN");
        }
    }
}
