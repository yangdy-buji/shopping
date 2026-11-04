package com.yuanyuan.search.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.CursorPage;
import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.search.infrastructure.ItemIndexStore;
import com.yuanyuan.search.infrastructure.OpenSearchClient.OpenSearchUnavailableException;
import com.yuanyuan.search.infrastructure.RebuildLock;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import net.javacrumbs.shedlock.core.SimpleLock;
import org.junit.jupiter.api.Test;

/** 部署后首次全量重建：别名不存在或仍是 item_v1 时重建；OpenSearch 不可达、拿不到锁时下个周期再试；成功后不再检测。 */
class IndexBootstrapJobTest {

    final SearchCatalogSource source = mock(SearchCatalogSource.class);
    final ProductIndexer indexer = mock(ProductIndexer.class);
    final ItemIndexStore store = mock(ItemIndexStore.class);
    final RebuildLock lock = mock(RebuildLock.class);
    final SimpleLock held = mock(SimpleLock.class);
    final JobHeartbeat heartbeat = mock(JobHeartbeat.class);
    final IndexRebuildService rebuild =
            new IndexRebuildService(source, indexer, store, lock, Clock.systemUTC(), 0.5, SearchMetrics.noop());
    final IndexBootstrapJob job = new IndexBootstrapJob(rebuild, heartbeat);

    @Test
    void existingFullIndexMeansNothingToDo() {
        when(store.needsInitialBuild()).thenReturn(false);

        job.run();
        job.run();

        assertThat(job.done()).isTrue();
        verify(store, times(1)).needsInitialBuild();
        verify(lock, never()).tryAcquire();
        verify(heartbeat, times(2)).success(IndexBootstrapJob.JOB);
    }

    @Test
    void unreachableOpenSearchIsRetriedThenBuildsOnce() {
        when(store.needsInitialBuild())
                .thenThrow(new OpenSearchUnavailableException("down", null))
                .thenReturn(true);
        when(lock.tryAcquire()).thenReturn(Optional.of(held));
        when(store.newIndexName()).thenReturn("item_v20261101000000");
        when(source.listIndexableProductIds(any(), anyInt())).thenReturn(new CursorPage<>(List.of(), null));
        when(indexer.build(any())).thenReturn(List.of());

        job.run();
        assertThat(job.done()).isFalse();

        job.run();
        assertThat(job.done()).isTrue();
        verify(store).createIndex("item_v20261101000000");
        verify(store).switchAlias("item_v20261101000000");
        verify(held).unlock();

        job.run();
        verify(store, times(2)).needsInitialBuild();
    }

    @Test
    void lockHeldElsewhereRetriesNextCycle() {
        when(store.needsInitialBuild()).thenReturn(true);
        when(lock.tryAcquire()).thenReturn(Optional.empty());

        job.run();

        assertThat(job.done()).isFalse();
        verify(store, never()).createIndex(any());
        verify(heartbeat, never()).success(any());
    }
}
