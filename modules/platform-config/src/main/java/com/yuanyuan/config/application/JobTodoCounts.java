package com.yuanyuan.config.application;

import com.yuanyuan.common.todo.TodoCountApi;
import com.yuanyuan.common.todo.TodoScope;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** 工作台“定时任务失败”待办（管理后台 #1 管理员；变更 iteration-5 #545）：连续失败或超期（与大盘、心跳告警同口径）。 */
@Component
class JobTodoCounts implements TodoCountApi {

    static final String TYPE = "JOB_FAILING";

    private final JdbcClient jdbc;

    JobTodoCounts(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Set<String> types() {
        return Set.of(TYPE);
    }

    @Override
    public Map<String, Long> countTodo(TodoScope scope, Long sellerId, List<String> types) {
        Map<String, Long> out = new LinkedHashMap<>();
        if (types == null || types.isEmpty() || types.contains(TYPE)) {
            out.put(TYPE, jdbc.sql("""
                            SELECT COUNT(*) FROM job_status
                             WHERE active = 1
                               AND (consecutive_failures > 0
                                    OR (period_seconds > 0
                                        AND COALESCE(last_success_at, registered_at)
                                            < UTC_TIMESTAMP(3) - INTERVAL 3 * period_seconds SECOND))""").query(Long.class).single());
        }
        return out;
    }
}
