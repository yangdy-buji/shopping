package com.yuanyuan.search.api;

import java.time.Instant;
import java.util.List;

/** 索引运维：全量重建（新建 item_vN → 导入 → 校验数量 → 切换别名 → 删旧索引）与单个产品重建。 */
public interface SearchIndexAdminApi {

    /** 异步执行，返回新索引名；已有重建在进行时抛 SEARCH_REBUILD_RUNNING。 */
    String rebuildIndex();

    void reindexProduct(long productId);

    IndexStatusView status();

    /**
     * @param aliasIndex 别名 item 当前指向的索引，尚未建立为空
     * @param indices 全部 item_v* 索引（重建中会多出一个）
     * @param lastRebuildResult 本实例最近一次重建：SUCCESS / FAILED: 原因；没有为空
     */
    record IndexStatusView(
            boolean available,
            String aliasIndex,
            long documentCount,
            List<String> indices,
            String lastRebuildIndex,
            Instant lastRebuildAt,
            String lastRebuildResult) {}
}
