package com.yuanyuan.selection.application;

import com.yuanyuan.common.todo.TodoCountApi;
import com.yuanyuan.common.todo.TodoScope;
import com.yuanyuan.selection.domain.SourceRules;
import com.yuanyuan.selection.infrastructure.SelectionRepository;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 工作台待办「热度来源合同将到期」（平台 SPI 计划 X1 步骤 8）：启用中的 LICENSED_VENDOR 来源 30 天内到期或没填到期日。与范围无关（同 JobTodoCounts）。 */
@Component
class SelectionTodoCounts implements TodoCountApi {

    static final String TYPE = "SELECTION_CONTRACT_EXPIRING";

    private final SelectionRepository repo;
    private final SelectionSettings settings;

    SelectionTodoCounts(SelectionRepository repo, SelectionSettings settings) {
        this.repo = repo;
        this.settings = settings;
    }

    @Override
    public Set<String> types() {
        return Set.of(TYPE);
    }

    @Override
    public Map<String, Long> countTodo(TodoScope scope, Long sellerId, List<String> types) {
        Map<String, Long> out = new LinkedHashMap<>();
        if (types == null || types.isEmpty() || types.contains(TYPE)) {
            out.put(TYPE, repo.contractsExpiringBy(settings.today().plusDays(SourceRules.CONTRACT_WARNING_DAYS)));
        }
        return out;
    }
}
