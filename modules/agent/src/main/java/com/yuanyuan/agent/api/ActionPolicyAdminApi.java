package com.yuanyuan.agent.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 动作级别与限额（管理后台「平台配置 → 自动化级别」，平台 SPI 计划 N2 步骤 2、5）：按动作 × 业务身份树显示生效级别与继承来源，编辑写
 * {@code agt_action_policy}。审计由调用方（web-admin）在同一事务内记录。
 */
public interface ActionPolicyAdminApi {

    /** 业务身份树上每个身份的本身配置与生效策略（根在前）。 */
    List<PolicyNodeView> tree(String actionCode);

    /**
     * 动作在某业务身份上的生效限额（沿身份树取到的整条策略的 limits；没有配置为空）。业务模块在 {@code validate} 里自查 L1 时网关不计数的上限用
     * （平台 SPI 计划 AGW）。
     */
    Map<String, BigDecimal> effectiveLimits(String actionCode, String bizCode);

    /**
     * 新增或修改一个身份上的策略（{@code expectedVersion} 为空表示新增）。
     *
     * @throws com.yuanyuan.common.BizException AGT_ACTION_NOT_FOUND、AGT_POLICY_INVALID（身份未登记、限额键不支持或为负）、AGT_POLICY_VERSION_CONFLICT
     */
    PolicyChange set(SetPolicyCommand cmd);

    /** 删除一个身份上的策略（改为继承父身份）。 */
    PolicyChange remove(String actionCode, String bizCode, int expectedVersion, long operatorId);

    /** @param expectedVersion 修改时为列表返回的版本，新增为空 */
    record SetPolicyCommand(
            String actionCode,
            String bizCode,
            ActionLevel level,
            Map<String, BigDecimal> limits,
            boolean shadow,
            Integer expectedVersion,
            long operatorId) {}

    /** 一条策略的取值（审计前后对比用）。 */
    record PolicyValue(ActionLevel level, Map<String, BigDecimal> limits, boolean shadow, int version) {}

    /**
     * @param before 修改前（新增时为空）
     * @param after 修改后（删除时为空）
     * @param bizCode 业务身份（放最后：与事件、api record 的 bizCode 约定一致，BizCodeConstructorGuardTest）
     */
    record PolicyChange(String actionCode, PolicyValue before, PolicyValue after, String bizCode) {}

    /**
     * @param own 本身份自己的配置（没有为空）
     * @param effectiveLevel 生效级别
     * @param effectiveLimits 生效限额（整条取自 source）
     * @param effectiveShadow 生效的影子模式
     * @param source 生效策略取自哪个身份；空 = 整条链都没配置（L0）
     */
    record PolicyNodeView(
            String bizCode,
            String name,
            String parentCode,
            String status,
            OwnPolicy own,
            ActionLevel effectiveLevel,
            Map<String, BigDecimal> effectiveLimits,
            boolean effectiveShadow,
            String source) {}

    record OwnPolicy(
            ActionLevel level,
            Map<String, BigDecimal> limits,
            boolean shadow,
            long changedBy,
            Instant changedAt,
            int version) {}
}
