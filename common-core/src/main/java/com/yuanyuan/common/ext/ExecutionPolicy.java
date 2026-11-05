package com.yuanyuan.common.ext;

/** 扩展点的执行策略（专题 §9.2）。 */
public enum ExecutionPolicy {
    /** 按优先级取第一个命中实现。 */
    FIRST_MATCH,
    /** 全部命中实现依次执行，结果由调用方汇总（校验类任一拒绝即拒绝）。 */
    ALL,
    /** 按优先级依次加工同一结果。 */
    REDUCE
}
