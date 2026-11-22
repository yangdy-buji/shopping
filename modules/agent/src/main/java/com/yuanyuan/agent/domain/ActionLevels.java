package com.yuanyuan.agent.domain;

import com.yuanyuan.agent.api.ActionLevel;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 提交时的级别降级（动作网关的同一段判定，平台 SPI 计划 N2 步骤 3；AI1 评测按它断言「外部文本输入不会到 L2」）：
 * 总开关 {@code agent.suggest-only} 一律 L0（KILL_SWITCH）；读过外部文本的提交不高于 L1（TAINTED）。限额、影子与执行失败的降级在网关里另做。
 */
public final class ActionLevels {

    public static final String KILL_SWITCH = "KILL_SWITCH";
    public static final String TAINTED = "TAINTED";

    private ActionLevels() {}

    /** @param flags 降级原因（按发生顺序） */
    public record Applied(ActionLevel level, Set<String> flags) {}

    public static Applied apply(ActionLevel policyLevel, boolean suggestOnly, boolean taintedInput) {
        ActionLevel level = policyLevel == null ? ActionLevel.L0 : policyLevel;
        Set<String> flags = new LinkedHashSet<>();
        if (suggestOnly) {
            level = ActionLevel.L0;
            flags.add(KILL_SWITCH);
        }
        if (taintedInput && level.compareTo(ActionLevel.L1) > 0) {
            level = ActionLevel.L1;
            flags.add(TAINTED);
        }
        return new Applied(level, flags);
    }
}
