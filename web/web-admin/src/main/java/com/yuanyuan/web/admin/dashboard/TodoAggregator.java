package com.yuanyuan.web.admin.dashboard;

import com.yuanyuan.common.todo.TodoCountApi;
import com.yuanyuan.common.todo.TodoScope;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

/**
 * 待办计数聚合（通知与统计 §8：web-admin 并行调用各领域 TodoCountApi，结果缓存 30 秒；变更 iteration-4 #386）。
 * 每个实现单独限时 2 秒：超时或失败只让它的类型标为不可用（值为空），不影响其他卡片；失败结果不缓存。
 */
@Component
class TodoAggregator implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(TodoAggregator.class);

    static final Duration TTL = Duration.ofSeconds(30);
    static final Duration TIMEOUT = Duration.ofSeconds(2);

    private final List<TodoCountApi> sources;
    private final Clock clock;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final Map<String, Cached> cache = new HashMap<>();

    private record Cached(Map<String, Long> counts, Instant expiresAt) {}

    TodoAggregator(List<TodoCountApi> sources, Clock clock) {
        this.sources = sources;
        this.clock = clock;
    }

    /** 计数结果：值为空表示该类型的来源本次不可用。 */
    Map<String, Long> counts(TodoScope scope, Long sellerId, Set<String> wanted) {
        String key = scope + ":" + sellerId;
        Instant now = clock.instant();
        Map<String, Long> all;
        synchronized (cache) {
            Cached c = cache.get(key);
            all = c != null && c.expiresAt().isAfter(now) ? c.counts() : null;
        }
        if (all == null) {
            all = load(scope, sellerId);
            if (!all.containsValue(null)) {
                synchronized (cache) {
                    cache.put(key, new Cached(all, now.plus(TTL)));
                }
            }
        }
        Map<String, Long> out = new LinkedHashMap<>();
        for (String t : wanted) {
            if (all.containsKey(t)) {
                out.put(t, all.get(t));
            }
        }
        return out;
    }

    private Map<String, Long> load(TodoScope scope, Long sellerId) {
        List<CompletableFuture<Map<String, Long>>> futures = new ArrayList<>();
        for (TodoCountApi s : sources) {
            futures.add(CompletableFuture.supplyAsync(() -> s.countTodo(scope, sellerId, List.of()), executor)
                    .orTimeout(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS));
        }
        Map<String, Long> out = new HashMap<>();
        for (int i = 0; i < sources.size(); i++) {
            TodoCountApi s = sources.get(i);
            try {
                out.putAll(futures.get(i).join());
            } catch (RuntimeException e) {
                log.warn("todo count source {} unavailable: {}", s.getClass().getSimpleName(), e.toString());
                s.types().forEach(t -> out.put(t, null));
            }
        }
        return out;
    }

    /** 测试用：清空缓存。 */
    void evictAll() {
        synchronized (cache) {
            cache.clear();
        }
    }

    @Override
    public void destroy() {
        executor.shutdownNow();
    }
}
