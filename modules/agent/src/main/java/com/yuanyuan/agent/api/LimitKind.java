package com.yuanyuan.agent.api;

/**
 * 限额类型（AI 自动化页「配置 → limits」：单次上限、每日次数、每日金额、幅度范围等，按动作定义）。动作在 {@link LimitSpec} 里把自己的限额键映射到这些类型，
 * 动作网关按类型检查与计数；策略里没写的键不限。计数窗口按洛杉矶业务日 / 业务周（周一起）。
 */
public enum LimitKind {
    /** 每个业务日自动执行的次数（按动作 × 业务身份）。 */
    COUNT_PER_DAY,
    /** 每个业务日自动执行的金额合计（{@link DryRunResult#amount()}）。 */
    AMOUNT_PER_DAY,
    /** 单次金额上限。 */
    AMOUNT_PER_CALL,
    /** 单次幅度上限（{@link DryRunResult#magnitude()} 的绝对值，如调价百分比）。 */
    MAGNITUDE_MAX,
    /** 同一对象（{@link DryRunResult#target()}）每个业务周自动执行的次数。 */
    COUNT_PER_TARGET_PER_WEEK,
    /** 同一对象每个业务日自动执行的次数（AI1：跟价「每个商品每天最多一次」）。 */
    COUNT_PER_TARGET_PER_DAY,
    /** 同一对象每个业务月自动执行的次数（AI1：物流异常补发或退款「每个买家每月一次」，对象为买家）。 */
    COUNT_PER_TARGET_PER_MONTH
}
