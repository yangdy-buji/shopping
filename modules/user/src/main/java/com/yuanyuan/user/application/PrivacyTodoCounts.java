package com.yuanyuan.user.application;

import com.yuanyuan.common.todo.TodoCountApi;
import com.yuanyuan.common.todo.TodoScope;
import com.yuanyuan.user.domain.PrivacyRules;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 隐私请求待办计数（管理后台工作台 #1；通知与统计 §8；切片 O 留的扩展点，变更 iteration-4 #326）。只读本模块的 privacy_request：
 * PRIVACY_REQUEST_DUE_SOON = 进行中、生效截止（延期后取延期截止）在 7 天内或已超期的请求（与到期提醒任务同一提前量）。
 */
@Component
class PrivacyTodoCounts implements TodoCountApi {

    static final String DUE_SOON = "PRIVACY_REQUEST_DUE_SOON";
    static final Set<String> TYPES = Set.of(DUE_SOON);

    private final JdbcClient jdbc;
    private final Clock clock;

    PrivacyTodoCounts(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public Set<String> types() {
        return TYPES;
    }

    @Override
    public Map<String, Long> countTodo(TodoScope scope, Long sellerId, List<String> types) {
        Map<String, Long> out = new LinkedHashMap<>();
        if (requested(types).contains(DUE_SOON)) {
            LocalDateTime limit =
                    LocalDateTime.ofInstant(clock.instant().plus(PrivacyRules.DUE_REMINDER_LEAD), ZoneOffset.UTC);
            out.put(
                    DUE_SOON,
                    jdbc.sql("""
                                    SELECT COUNT(*) FROM privacy_request
                                     WHERE status IN ('RECEIVED', 'IN_PROGRESS')
                                       AND COALESCE(extended_due_at, due_at) <= :limit""").param("limit", limit).query(Long.class).single());
        }
        return out;
    }
}
