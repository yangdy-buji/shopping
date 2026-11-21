package com.yuanyuan.agent.api;

/**
 * 自动化级别（AI 自动化页「自动化分级 → 四个级别」）。规则直接能做的事不在这张表里。
 *
 * <ul>
 *   <li>{@link #L0}：只建议，不准备任何变更（收件箱条目不可「批准即执行」）；
 *   <li>{@link #L1}：自动准备成草稿，人在收件箱批准、修改或驳回；
 *   <li>{@link #L2}：限额内自动生效，事后通知，可一键回滚；超限额降为 L1；
 *   <li>{@link #L3}：自主（N2 与 L2 同样按限额执行；按预算自主决策在 AI2）。
 * </ul>
 */
public enum ActionLevel {
    L0,
    L1,
    L2,
    L3;

    /** 是否会不经人直接执行。 */
    public boolean automatic() {
        return this == L2 || this == L3;
    }

    /** 两者中较低的级别。 */
    public ActionLevel cap(ActionLevel max) {
        return compareTo(max) <= 0 ? this : max;
    }
}
