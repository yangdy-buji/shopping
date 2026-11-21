package com.yuanyuan.agent.api;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 回滚句柄：动作执行后记下的「怎么撤销」（如旧标题），存进动作记录，收件箱一键撤销时交回动作的 {@code rollback}。
 *
 * @param data 动作自定义的键值（不放个人信息）
 */
public record RollbackHandle(Map<String, String> data) {

    public RollbackHandle {
        data = data == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(data));
    }

    public String get(String key) {
        return data.get(key);
    }
}
