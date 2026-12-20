package com.yuanyuan.search.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.CursorPage;
import com.yuanyuan.search.infrastructure.ItemIndexStore;
import com.yuanyuan.search.infrastructure.RebuildLock;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

/** 全量重建开始时先清上次中断留下的物理索引（review 2026-12-19 R-05）。 */
class IndexRebuildOrphansTest {

    static final String INDEX = "item_v20261219042000000";

    final SearchCatalogSource source = mock(SearchCatalogSource.class);
    final ProductIndexer indexer = mock(ProductIndexer.class);
    final ItemIndexStore store = mock(ItemIndexStore.class);
    final IndexRebuildService rebuild = new IndexRebuildService(
            source, indexer, store, mock(RebuildLock.class), Clock.systemUTC(), 0.5, SearchMetrics.noop());

    void emptyCatalog() {
        when(source.listIndexableProductIds(any(), anyInt())).thenReturn(new CursorPage<>(List.of(), null));
        when(indexer.build(any())).thenReturn(List.of());
    }

    @Test
    void orphansAreDeletedBeforeTheNewIndexIsCreated() {
        emptyCatalog();
        when(store.deleteOrphans()).thenReturn(List.of("item_v20261210042000000"));

        assertThat(rebuild.runLocked(INDEX)).isTrue();

        InOrder order = inOrder(store);
        order.verify(store).deleteOrphans();
        order.verify(store).createIndex(INDEX);
        order.verify(store).switchAlias(INDEX);
    }

    /** 清理失败不挡重建：切换别名后还会再删一次其余索引。 */
    @Test
    void cleanupFailureDoesNotAbortTheRebuild() {
        emptyCatalog();
        when(store.deleteOrphans()).thenThrow(new IllegalStateException("delete index item_v2 failed: 503"));

        assertThat(rebuild.runLocked(INDEX)).isTrue();

        verify(store).createIndex(INDEX);
        verify(store).switchAlias(INDEX);
    }
}
