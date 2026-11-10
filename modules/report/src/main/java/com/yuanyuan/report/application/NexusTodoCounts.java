package com.yuanyuan.report.application;

import com.yuanyuan.common.todo.TodoCountApi;
import com.yuanyuan.common.todo.TodoScope;
import com.yuanyuan.report.api.TaxNexusApi;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 经济关联待办（管理后台 #1 财务，变更 iteration-5 #541）：接近或达到阈值且尚未登记的州数。12 个月聚合查询单独一个来源：
 * 慢了只这张卡片降级（工作台单来源 2 秒超时），不连累钱货与金额差异。
 */
@Component
class NexusTodoCounts implements TodoCountApi {

    static final String TYPE = "TAX_NEXUS_ATTENTION";

    private final TaxNexusApi nexus;

    NexusTodoCounts(TaxNexusApi nexus) {
        this.nexus = nexus;
    }

    @Override
    public Set<String> types() {
        return Set.of(TYPE);
    }

    @Override
    public Map<String, Long> countTodo(TodoScope scope, Long sellerId, List<String> types) {
        if (types != null && !types.isEmpty() && !types.contains(TYPE)) {
            return Map.of();
        }
        return Map.of(
                TYPE,
                nexus.monitor().rows().stream()
                        .filter(r -> !r.registered() && !"OK".equals(r.status()))
                        .count());
    }
}
