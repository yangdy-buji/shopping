package com.yuanyuan.search.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CursorPage;
import com.yuanyuan.search.api.SearchError;
import com.yuanyuan.search.api.SearchIndexAdminApi;
import com.yuanyuan.search.domain.ItemDocument;
import com.yuanyuan.search.infrastructure.ItemIndexStore;
import com.yuanyuan.search.infrastructure.OpenSearchClient.OpenSearchUnavailableException;
import com.yuanyuan.search.infrastructure.RebuildLock;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import net.javacrumbs.shedlock.core.SimpleLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 全量重建（搜索与导购“全量重建”）：新建 item_vN → 按 listIndexableProductIds 全量导入（回查商品、价格、库存）→ 校验数量
 * → 原子切换别名 → 删除旧索引。重建期间的增量写入同时落到新旧索引（{@link ItemIndexStore}），切换后不丢更新。
 * 数量校验不通过时删除新索引、不切别名。
 */
@Service
public class IndexRebuildService implements SearchIndexAdminApi {

    private static final Logger log = LoggerFactory.getLogger(IndexRebuildService.class);
    static final int BATCH = 200;

    private final SearchCatalogSource source;
    private final ProductIndexer indexer;
    private final ItemIndexStore store;
    private final RebuildLock lock;
    private final Clock clock;
    private final double minRatio;
    private final SearchMetrics metrics;

    private volatile String lastIndex;
    private volatile Instant lastAt;
    private volatile String lastResult;

    public IndexRebuildService(
            SearchCatalogSource source,
            ProductIndexer indexer,
            ItemIndexStore store,
            RebuildLock lock,
            Clock clock,
            @Value("${shop.search.rebuild.min-ratio:0.5}") double minRatio,
            SearchMetrics metrics) {
        this.source = source;
        this.indexer = indexer;
        this.store = store;
        this.lock = lock;
        this.clock = clock;
        this.minRatio = minRatio;
        this.metrics = metrics;
    }

    @Override
    public String rebuildIndex() {
        SimpleLock held = lock.tryAcquire().orElseThrow(() -> new BizException(SearchError.SEARCH_REBUILD_RUNNING));
        String index = store.newIndexName();
        Thread.ofVirtual().name("search-rebuild").start(() -> {
            try {
                runLocked(index);
            } finally {
                held.unlock();
            }
        });
        return index;
    }

    /** 定时任务入口：拿不到锁（另一实例或后台触发正在重建）直接跳过。 */
    public Optional<String> rebuildIfIdle() {
        Optional<SimpleLock> held = lock.tryAcquire();
        if (held.isEmpty()) {
            return Optional.empty();
        }
        try {
            String index = store.newIndexName();
            return runLocked(index) ? Optional.of(index) : Optional.empty();
        } finally {
            held.get().unlock();
        }
    }

    /**
     * 部署后的首次全量重建（worker 的 {@code IndexBootstrapJob} 调用）：别名不存在或仍是增量引导出的 item_v1 时重建一次。
     * 拿不到重建锁（另一实例或后台正在重建）、OpenSearch 不可达或重建失败时返回 false，由下个周期再试；
     * 已有全量索引或本次重建成功返回 true，调用方此后不再检测。
     */
    public boolean initialBuildIfNeeded() {
        try {
            if (!store.needsInitialBuild()) {
                return true;
            }
        } catch (RuntimeException e) {
            log.warn("search index bootstrap check skipped: {}", e.getMessage());
            return false;
        }
        log.info("search index has never been fully built, starting initial rebuild");
        return rebuildIfIdle().isPresent();
    }

    /** 同步执行一次重建（调用方已持锁）。返回是否成功切换别名。 */
    boolean runLocked(String index) {
        lastIndex = index;
        lastAt = clock.instant();
        try {
            long previous =
                    Optional.ofNullable(store.aliasIndex()).map(store::count).orElse(0L);
            deleteOrphans();
            store.createIndex(index);
            long written = 0;
            String cursor = null;
            do {
                CursorPage<Long> page = source.listIndexableProductIds(cursor, BATCH);
                long version = clock.millis();
                List<ItemDocument> docs = indexer.build(page.items());
                store.bulkIndex(index, docs, version);
                written += docs.size();
                cursor = page.nextCursor();
            } while (cursor != null);
            store.refresh(index);
            long count = store.count(index);
            // 重建期间的增量删除可能让 count 略小于导入数；明显偏少说明导入失败
            if (count < Math.floor(written * 0.95) || (previous > 0 && count < previous * minRatio)) {
                store.deleteIndex(index);
                lastResult = "FAILED: count check (written " + written + ", indexed " + count + ", previous " + previous
                        + ")";
                log.error("search rebuild {} aborted: {}", index, lastResult);
                metrics.indexWriteFailed(SearchMetrics.WRITE_REBUILD);
                return false;
            }
            store.switchAlias(index);
            lastResult = "SUCCESS: " + count + " documents";
            log.info("search rebuild {} done: {} documents", index, count);
            return true;
        } catch (RuntimeException e) {
            lastResult = "FAILED: " + e.getMessage();
            log.error("search rebuild {} failed", index, e);
            metrics.indexWriteFailed(SearchMetrics.WRITE_REBUILD);
            try {
                store.deleteIndex(index);
            } catch (RuntimeException ignored) {
                // 索引不可达时留给下次重建清理（开始时与切换别名后都会删其余 item_v*）
            }
            return false;
        }
    }

    /**
     * 清掉上次重建中断留下的物理索引（进程被杀或抛 Error 时走不到失败分支的删除），否则增量写入会一直多写一份。
     * 已持重建锁，此时不是别名指向的 item_v* 都没人在用。清理失败只记日志：切换别名后还会再删一次。
     */
    private void deleteOrphans() {
        try {
            List<String> deleted = store.deleteOrphans();
            if (!deleted.isEmpty()) {
                log.warn(
                        "search rebuild removed {} orphan indices left by an interrupted rebuild: {}",
                        deleted.size(),
                        deleted);
            }
        } catch (RuntimeException e) {
            log.warn("search rebuild could not remove orphan indices: {}", e.getMessage());
        }
    }

    @Override
    public void reindexProduct(long productId) {
        try {
            indexer.reindex(productId);
        } catch (OpenSearchUnavailableException e) {
            throw new BizException(SearchError.SEARCH_UNAVAILABLE);
        }
    }

    @Override
    public IndexStatusView status() {
        try {
            String alias = store.aliasIndex();
            return new IndexStatusView(
                    true,
                    alias,
                    alias == null ? 0 : store.count(alias),
                    store.physicalIndices(),
                    lastIndex,
                    lastAt,
                    lastResult);
        } catch (RuntimeException e) {
            return new IndexStatusView(false, null, 0, List.of(), lastIndex, lastAt, lastResult);
        }
    }
}
