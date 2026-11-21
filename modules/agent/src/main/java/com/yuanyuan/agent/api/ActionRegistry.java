package com.yuanyuan.agent.api;

import java.util.List;
import java.util.Optional;

/** 已登记的动作（Spring 里所有 {@link AgentAction} bean；启动时写入 {@code agt_action_def}）。 */
public interface ActionRegistry {

    Optional<AgentAction<?, ?>> get(String code);

    List<ActionDefinition> list();

    /**
     * @param limitKeys 限额键 → 类型名
     */
    record ActionDefinition(
            String code,
            String name,
            boolean rollbackable,
            boolean externalVisible,
            RiskProfile risk,
            java.util.Map<String, LimitKind> limitKeys) {}
}
