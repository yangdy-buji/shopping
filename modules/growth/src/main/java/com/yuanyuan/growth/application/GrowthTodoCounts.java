package com.yuanyuan.growth.application;

import com.yuanyuan.common.todo.TodoCountApi;
import com.yuanyuan.common.todo.TodoScope;
import com.yuanyuan.growth.infrastructure.PublishRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 工作台待办（平台 SPI 计划 G3、G4；动作网关收件箱 N2 合并前的通知方式）：近 7 天发布失败的变体（不再自动重试，需运营处理）、到点待人工发布的变体（新账号预热期）、引用商品已恢复可售的暂停帖子（G4，建议重新排期）。
 */
@Component
class GrowthTodoCounts implements TodoCountApi {

    static final String FAILED = "GROWTH_PUBLISH_FAILED";
    static final String MANUAL = "GROWTH_MANUAL_DUE";
    /** G4：引用商品已恢复可售的暂停帖子，建议重新排期（动作网关收件箱 N2 合并前的替代）。 */
    static final String RESUME = "GROWTH_RESUME_SUGGESTED";

    static final Duration FAILED_WINDOW = Duration.ofDays(7);

    private final PublishRepository repo;
    private final com.yuanyuan.growth.infrastructure.LinkageRepository linkage;
    private final Clock clock;

    GrowthTodoCounts(
            PublishRepository repo, com.yuanyuan.growth.infrastructure.LinkageRepository linkage, Clock clock) {
        this.repo = repo;
        this.linkage = linkage;
        this.clock = clock;
    }

    @Override
    public Set<String> types() {
        return Set.of(FAILED, MANUAL, RESUME);
    }

    @Override
    public Map<String, Long> countTodo(TodoScope scope, Long sellerId, List<String> types) {
        Map<String, Long> out = new LinkedHashMap<>();
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        if (types == null || types.isEmpty() || types.contains(FAILED)) {
            out.put(FAILED, repo.countByStatus("FAILED", now.minus(FAILED_WINDOW)));
        }
        if (types == null || types.isEmpty() || types.contains(MANUAL)) {
            out.put(MANUAL, repo.countByStatus("MANUAL_DUE", LocalDateTime.of(2000, 1, 1, 0, 0)));
        }
        if (types == null || types.isEmpty() || types.contains(RESUME)) {
            out.put(RESUME, linkage.countResumeSuggested());
        }
        return out;
    }
}
