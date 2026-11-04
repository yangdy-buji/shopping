package com.yuanyuan.search.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.product.api.PriceQueryApi;
import com.yuanyuan.search.infrastructure.ItemIndexStore;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Profile;

/** 索引写失败计数与磁盘巡检（变更 iteration-5 #304）。真实 403 见 app 的 SearchWriteBlockedIntegrationTest。 */
class SearchClusterProbeJobTest {

    final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    final SearchMetrics metrics = new SearchMetrics(meters, null);
    final ItemIndexStore store = mock(ItemIndexStore.class);
    final JobHeartbeat heartbeat = mock(JobHeartbeat.class);

    double gauge(String name) {
        return meters.get(name).gauge().value();
    }

    double writeFailed(String op) {
        return meters.get("shop.search.index.write.failed")
                .tag("op", op)
                .counter()
                .count();
    }

    @Test
    void gaugesStartUnknownAndCountersAtZero() {
        assertThat(gauge("shop.search.disk.used.percent")).isEqualTo(-1.0);
        assertThat(gauge("shop.search.write.blocked")).isEqualTo(-1.0);
        assertThat(writeFailed("incremental")).isZero();
        assertThat(writeFailed("rebuild")).isZero();
    }

    @Test
    void probeUpdatesGaugesAndHeartbeat() {
        when(store.diskUsedPercent()).thenReturn(91);
        when(store.writeBlocked()).thenReturn(1);
        new SearchClusterProbeJob(store, metrics, heartbeat).run();
        assertThat(gauge("shop.search.disk.used.percent")).isEqualTo(91.0);
        assertThat(gauge("shop.search.write.blocked")).isEqualTo(1.0);
        verify(heartbeat).success(SearchClusterProbeJob.JOB);
    }

    @Test
    void runsOnlyOnTheWorker() {
        assertThat(SearchClusterProbeJob.class.getAnnotation(Profile.class).value())
                .containsExactly("worker");
    }

    @Test
    void writeFailureIsCountedAndStillThrownSoTheEventStaysIncomplete() {
        SearchCatalogSource source = mock(SearchCatalogSource.class);
        when(source.getProductsForIndex(any())).thenReturn(List.of());
        doThrow(new IllegalStateException("bulk write failed: 403")).when(store).put(anyLong(), any(), anyLong());
        ProductIndexer indexer = new ProductIndexer(
                source,
                mock(PriceQueryApi.class),
                mock(StockQueryApi.class),
                mock(CategoryCache.class),
                store,
                Clock.systemUTC(),
                metrics);
        assertThatThrownBy(() -> indexer.reindex(7L)).isInstanceOf(IllegalStateException.class);
        assertThat(writeFailed("incremental")).isEqualTo(1.0);
    }

    @Test
    void noopMetricsDoNotFail() {
        SearchMetrics noop = SearchMetrics.noop();
        noop.indexWriteFailed(SearchMetrics.WRITE_REBUILD);
        noop.clusterProbe(1, 0);
    }
}
