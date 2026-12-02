package com.yuanyuan.search.application;

import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.search.domain.SearchTerms;
import com.yuanyuan.search.infrastructure.SearchQueryStatMapper;
import com.yuanyuan.search.infrastructure.SearchQueryStatMapper.StatDelta;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 查询统计（search_query_stat，不含 buyer_id）：先进本实例的有界内存缓冲，定期累加写库，搜索路径不写库。
 * 搜索请求落在 web 实例，而调度只在 worker 启用（WorkerConfiguration），所以刷盘用本类自己的后台线程：每个实例只刷自己的缓冲，不加 ShedLock。
 * 进程崩溃最多丢一个刷盘周期的计数（统计用途可接受）；疑似个人信息的词在进入缓冲前丢弃，也不写日志。
 */
@Component
public class QueryStatRecorder {

    private static final Logger log = LoggerFactory.getLogger(QueryStatRecorder.class);
    static final ZoneId BIZ_ZONE = SiteContext.businessZone();
    static final int MAX_KEYS = 20_000;
    private static final int BATCH = 500;

    private record Key(LocalDate bizDate, String query) {}

    private static final class Counters {
        final AtomicInteger searches = new AtomicInteger();
        final AtomicInteger zero = new AtomicInteger();
        final AtomicInteger clicks = new AtomicInteger();
    }

    private final SearchQueryStatMapper mapper;
    private final Clock clock;
    private final Duration flushInterval;
    private final AtomicReference<Map<Key, Counters>> buffer = new AtomicReference<>(new ConcurrentHashMap<>());
    private ScheduledExecutorService flusher;

    QueryStatRecorder(
            SearchQueryStatMapper mapper,
            Clock clock,
            @Value("${shop.search.query-stat.flush-interval:PT30S}") Duration flushInterval) {
        this.mapper = mapper;
        this.clock = clock;
        this.flushInterval = flushInterval;
    }

    /** @param zeroResult 买家最终看到零结果（减词重试之后） */
    void recordSearch(String normalizedQuery, boolean zeroResult) {
        Counters c = counters(normalizedQuery);
        if (c != null) {
            c.searches.incrementAndGet();
            if (zeroResult) {
                c.zero.incrementAndGet();
            }
        }
    }

    void recordClick(String rawQuery) {
        Counters c = counters(SearchTerms.normalize(rawQuery));
        if (c != null) {
            c.clicks.incrementAndGet();
        }
    }

    private Counters counters(String normalized) {
        if (normalized.isEmpty() || SearchTerms.looksSensitive(normalized)) {
            return null;
        }
        Key key = new Key(LocalDate.ofInstant(clock.instant(), BIZ_ZONE), normalized);
        Map<Key, Counters> map = buffer.get();
        Counters existing = map.get(key);
        if (existing != null) {
            return existing;
        }
        // 有界：恶意灌入不同的词不会撑爆内存，超出部分本周期不计
        return map.size() >= MAX_KEYS ? null : map.computeIfAbsent(key, k -> new Counters());
    }

    /** 换出当前缓冲并累加写库；失败时把未写入的计数放回（只丢超出上限的部分）。 */
    synchronized void flush() {
        Map<Key, Counters> current = buffer.getAndSet(new ConcurrentHashMap<>());
        if (current.isEmpty()) {
            return;
        }
        List<StatDelta> rows = new ArrayList<>(current.size());
        current.forEach((k, c) ->
                rows.add(new StatDelta(k.bizDate(), k.query(), c.searches.get(), c.zero.get(), c.clicks.get())));
        for (int i = 0; i < rows.size(); i += BATCH) {
            List<StatDelta> batch = rows.subList(i, Math.min(i + BATCH, rows.size()));
            try {
                mapper.accumulate(batch);
            } catch (RuntimeException e) {
                log.warn("search query stat flush failed: {}", e.getClass().getSimpleName());
                restore(rows.subList(i, rows.size()));
                return;
            }
        }
    }

    private void restore(List<StatDelta> rows) {
        Map<Key, Counters> map = buffer.get();
        for (StatDelta d : rows) {
            Key key = new Key(d.bizDate(), d.query());
            if (map.size() < MAX_KEYS || map.containsKey(key)) {
                Counters c = map.computeIfAbsent(key, k -> new Counters());
                c.searches.addAndGet(d.searchCount());
                c.zero.addAndGet(d.zeroResultCount());
                c.clicks.addAndGet(d.clickCount());
            }
        }
    }

    @PostConstruct
    void start() {
        flusher = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "search-query-stat-flush");
            t.setDaemon(true);
            return t;
        });
        long ms = flushInterval.toMillis();
        flusher.scheduleWithFixedDelay(this::flushQuietly, ms, ms, TimeUnit.MILLISECONDS);
    }

    private void flushQuietly() {
        try {
            flush();
        } catch (RuntimeException e) {
            log.warn("search query stat flush failed: {}", e.getClass().getSimpleName());
        }
    }

    @PreDestroy
    void stop() {
        if (flusher != null) {
            flusher.shutdownNow();
        }
        flushQuietly();
    }
}
