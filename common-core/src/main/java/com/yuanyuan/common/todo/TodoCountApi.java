package com.yuanyuan.common.todo;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 统一待办计数（通知与统计 §8；总纲“待办计数与经营统计（G12）”；变更 iteration-4 #386）。各领域模块各自实现（只读自己的表），
 * web-admin 并行聚合并缓存 30 秒，单个模块超时或失败只让它的卡片降级。待办类型名全局唯一，按领域前缀约定见各实现。
 */
public interface TodoCountApi {

    /** 本实现提供的待办类型（web-admin 据此只向有关实现请求）。 */
    Set<String> types();

    /**
     * 计数；只返回 types 中被请求的类型，未知类型忽略。
     *
     * @param sellerId OPS 范围可为空；一期自营 = 1
     * @param types 为空表示本实现的全部类型
     */
    Map<String, Long> countTodo(TodoScope scope, Long sellerId, List<String> types);

    /** 过滤请求的类型（types 为空取全部）。 */
    default Set<String> requested(List<String> types) {
        if (types == null || types.isEmpty()) {
            return types();
        }
        Set<String> out = new java.util.LinkedHashSet<>(types);
        out.retainAll(types());
        return out;
    }
}
