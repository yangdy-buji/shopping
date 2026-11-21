package com.yuanyuan.agent.domain;

import com.yuanyuan.agent.api.ActionLevel;
import com.yuanyuan.spi.BizIdentity;
import java.math.BigDecimal;
import java.util.Map;

/**
 * 「动作 × 业务身份」的策略查找（平台 SPI 计划 N2 步骤 2；SPI 规范页「业务身份规范 → 编码与继承」）：沿 {@link BizIdentity#chain()} 从自身到根，
 * 取第一个配置了策略的身份，级别、限额与影子模式作为一条策略整体继承（待定 N2-1：不按键合并，避免「级别取子、限额取父」的组合）；整条链都没有为 L0。
 */
public final class ActionPolicyResolver {

    private ActionPolicyResolver() {}

    /** 一个身份上配置的策略。 */
    public record Policy(ActionLevel level, Map<String, BigDecimal> limits, boolean shadow) {
        public Policy {
            limits = limits == null ? Map.of() : Map.copyOf(limits);
        }
    }

    /**
     * @param policy 生效策略
     * @param source 取自哪个身份；{@code null} = 整条链都没配置
     */
    public record Resolved(Policy policy, String source) {
        public ActionLevel level() {
            return policy.level();
        }
    }

    public static final Policy DEFAULT = new Policy(ActionLevel.L0, Map.of(), false);

    /**
     * @param configured 这个动作在各身份上的策略（键为身份编码）
     */
    public static Resolved resolve(BizIdentity identity, Map<String, Policy> configured) {
        for (BizIdentity id : identity.chain()) {
            Policy p = configured.get(id.code());
            if (p != null) {
                return new Resolved(p, id.code());
            }
        }
        return new Resolved(DEFAULT, null);
    }
}
