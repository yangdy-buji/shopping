package com.yuanyuan.common.ext;

/** 扩展实现抛出异常时的降级（专题 §9.5：校验类拒绝，装饰类跳过）。 */
public enum FailureMode {
    /** 异常原样抛给调用方。 */
    REJECT,
    /** 记日志与指标，跳过这个实现。业务异常（BizException）同样跳过。 */
    SKIP
}
