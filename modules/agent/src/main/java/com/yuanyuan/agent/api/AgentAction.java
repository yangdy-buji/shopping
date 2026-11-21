package com.yuanyuan.agent.api;

import com.yuanyuan.spi.BizContext;
import java.util.Optional;

/**
 * AI 写操作（平台 SPI 计划 N2 步骤 1，设计变更 platform-spi #520–#539）：每个写工具对应一个动作，只能经动作网关执行
 * （AI 自动化页「智能体架构 → 组成」）。实现为 Spring bean，启动时登记进 {@code agt_action_def}。
 *
 * <p>输入 {@code I} 与输出 {@code O} 须能用 JSON 往返（输入以 JSON 提交、存进动作记录）；输入里只放内部 id 与业务字段，不放个人信息。
 *
 * @param <I> 输入
 * @param <O> 执行结果
 */
public interface AgentAction<I, O> {

    /** 动作编码（{@code <领域>.<对象>.<动作>}，如 {@code product.title.update}）。 */
    String code();

    /** 后台显示名。 */
    String name();

    Class<I> inputType();

    /** 支持的限额键。 */
    LimitSpec limits();

    /** 风险四问。 */
    RiskProfile risk();

    /** 是否对外可见（买家看得到）。 */
    default boolean externalVisible() {
        return risk().buyerVisible();
    }

    /** 规则校验（代码重算数字、引用对象必须存在）：不通过的提交记 REJECTED，不进收件箱；人批准时再校验一次。 */
    ValidationResult validate(I input, BizContext biz);

    /** 试运行：不改数据。 */
    DryRunResult dryRun(I input);

    /**
     * 执行。须幂等：同一 {@code idempotencyKey} 重复调用不重复生效。
     *
     * @param operatorId 批准人员工 id；自动执行为 0
     */
    O execute(I input, String idempotencyKey, long operatorId);

    /** 执行结果对应的回滚句柄；不可回滚的动作返回空。 */
    Optional<RollbackHandle> rollbackHandle(O output);

    /**
     * 按句柄撤销。对象在执行后又被改过时应拒绝（{@code AGT_ROLLBACK_CONFLICT}），不覆盖别人的修改。
     *
     * @param idempotencyKey 与执行的键不同
     */
    void rollback(RollbackHandle handle, String idempotencyKey, long operatorId);
}
