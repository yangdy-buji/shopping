package com.yuanyuan.search.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.search.infrastructure.OpenSearchClient.Response;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import tools.jackson.databind.json.JsonMapper;

/** 重建中断残留的物理索引（review 2026-12-19 R-05）：不是别名当前指向的 item_v* 在下次重建开始时清掉。 */
class ItemIndexStoreOrphansTest {

    final OpenSearchClient client = mock(OpenSearchClient.class);
    final JsonMapper json = JsonMapper.builder().build();
    final ItemIndexStore store = new ItemIndexStore(client, 0, Clock.systemUTC(), null, List::of);

    void alias(int status, String body) {
        when(client.query(any(), eq("/_alias/item"), any())).thenReturn(new Response(status, json.readTree(body)));
    }

    void indices(String... names) {
        StringBuilder b = new StringBuilder("[");
        for (String n : names) {
            b.append(b.length() > 1 ? "," : "")
                    .append("{\"index\":\"")
                    .append(n)
                    .append("\"}");
        }
        when(client.query(any(), contains("_cat/indices/item_v"), any()))
                .thenReturn(new Response(200, json.readTree(b.append("]").toString())));
        when(client.write(eq(HttpMethod.DELETE), startsWith("/item_v"), any()))
                .thenReturn(new Response(200, json.readTree("{}")));
    }

    @Test
    void picksEverythingExceptTheAliasTarget() {
        assertThat(ItemIndexStore.orphans(
                        List.of("item_v1", "item_v20261201042000000", "item_v20261210042000000"),
                        "item_v20261201042000000"))
                .containsExactly("item_v1", "item_v20261210042000000");
        assertThat(ItemIndexStore.orphans(List.of("item_v20261201042000000"), "item_v20261201042000000"))
                .isEmpty();
        assertThat(ItemIndexStore.orphans(List.of(), null)).isEmpty();
    }

    /** 别名还没有（首次引导）：初始索引 item_v1 可能正被另一实例的增量写入挂别名，不删；其余都是残留。 */
    @Test
    void keepsTheBootstrapIndexWhileThereIsNoAlias() {
        assertThat(ItemIndexStore.orphans(List.of("item_v1", "item_v20261210042000000"), null))
                .containsExactly("item_v20261210042000000");
        // 别名已指向 item_v1（只有增量引导出的索引）时它是当前索引
        assertThat(ItemIndexStore.orphans(List.of("item_v1", "item_v20261210042000000"), "item_v1"))
                .containsExactly("item_v20261210042000000");
    }

    @Test
    void deletesOrphansAndLeavesTheServingIndex() {
        alias(200, "{\"item_v20261201042000000\":{\"aliases\":{\"item\":{}}}}");
        indices("item_v20261201042000000", "item_v20261210042000000", "item_v20261215042000000");

        assertThat(store.deleteOrphans()).containsExactly("item_v20261210042000000", "item_v20261215042000000");

        verify(client).write(HttpMethod.DELETE, "/item_v20261210042000000", null);
        verify(client).write(HttpMethod.DELETE, "/item_v20261215042000000", null);
        verify(client, never()).write(HttpMethod.DELETE, "/item_v20261201042000000", null);
    }

    @Test
    void withoutAliasOnlyTheBootstrapIndexSurvives() {
        alias(404, "{}");
        indices("item_v1", "item_v20261210042000000");

        assertThat(store.deleteOrphans()).containsExactly("item_v20261210042000000");

        verify(client, never()).write(HttpMethod.DELETE, "/item_v1", null);
    }

    /** 切换别名后的清理与原来一致：只留新索引。 */
    @Test
    void switchAliasStillDeletesEverythingButTheNewIndex() {
        when(client.json()).thenReturn(json);
        when(client.query(any(), eq("/_alias/item"), any()))
                .thenReturn(new Response(200, json.readTree("{\"item_v1\":{}}")))
                .thenReturn(new Response(200, json.readTree("{\"item_v20261215042000000\":{}}")));
        when(client.write(eq(HttpMethod.POST), eq("/_aliases"), any()))
                .thenReturn(new Response(200, json.readTree("{}")));
        indices("item_v1", "item_v20261210042000000", "item_v20261215042000000");

        store.switchAlias("item_v20261215042000000");

        verify(client).write(HttpMethod.DELETE, "/item_v1", null);
        verify(client).write(HttpMethod.DELETE, "/item_v20261210042000000", null);
        verify(client, never()).write(HttpMethod.DELETE, "/item_v20261215042000000", null);
    }
}
