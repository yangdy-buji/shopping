package com.yuanyuan.search.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.search.infrastructure.OpenSearchClient.OpenSearchUnavailableException;
import com.yuanyuan.search.infrastructure.OpenSearchClient.Response;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** 磁盘与写入块巡检的解析与失败路径（变更 iteration-5 #304）。 */
class ItemIndexStoreClusterProbeTest {

    final OpenSearchClient client = mock(OpenSearchClient.class);
    final JsonMapper json = JsonMapper.builder().build();
    final ItemIndexStore store = new ItemIndexStore(client, 0, Clock.systemUTC(), null, List::of);

    void allocation(int status, String body) {
        when(client.query(any(), contains("_cat/allocation"), any()))
                .thenReturn(new Response(status, json.readTree(body)));
    }

    void blocks(int status, String body) {
        when(client.query(any(), contains("_cluster/state/blocks"), any()))
                .thenReturn(new Response(status, json.readTree(body)));
    }

    @Test
    void takesTheHighestNodeAndIgnoresUnassignedRows() {
        allocation(200, """
                [{"node":"a","disk.percent":"71"},{"node":"b","disk.percent":"88"},
                 {"node":"UNASSIGNED","disk.percent":null}]""");
        assertThat(store.diskUsedPercent()).isEqualTo(88);
    }

    @Test
    void diskIsUnknownWhenTheQueryFails() {
        allocation(500, "{}");
        assertThat(store.diskUsedPercent()).isEqualTo(-1);
        when(client.query(any(), contains("_cat/allocation"), any()))
                .thenThrow(new OpenSearchUnavailableException("down"));
        assertThat(store.diskUsedPercent()).isEqualTo(-1);
    }

    @Test
    void reportsGlobalAndIndexBlocks() {
        blocks(200, "{\"blocks\":{}}");
        assertThat(store.writeBlocked()).isZero();
        blocks(200, "{\"blocks\":{\"indices\":{\"item_v1\":{\"12\":{}}}}}");
        assertThat(store.writeBlocked()).isEqualTo(1);
        blocks(200, "{\"blocks\":{\"global\":{\"10\":{}}}}");
        assertThat(store.writeBlocked()).isEqualTo(1);
    }

    @Test
    void blocksAreUnknownWhenTheQueryFails() {
        blocks(503, "{}");
        assertThat(store.writeBlocked()).isEqualTo(-1);
        when(client.query(any(), contains("_cluster/state/blocks"), any()))
                .thenThrow(new OpenSearchUnavailableException("down"));
        assertThat(store.writeBlocked()).isEqualTo(-1);
    }
}
