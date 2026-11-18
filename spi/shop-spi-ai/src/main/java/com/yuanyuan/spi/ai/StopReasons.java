package com.yuanyuan.spi.ai;

/** {@link CompletionResult#stopReason()} 的标准取值（与 Claude API 的 stop_reason 同名；其他提供方映射到这些值）。 */
public final class StopReasons {

    /** 正常结束。 */
    public static final String END_TURN = "end_turn";

    /** 达到输出上限（结构化输出可能不完整）。 */
    public static final String MAX_TOKENS = "max_tokens";

    /** 模型拒答：不是异常，平台按结果处理（审计 outcome = REFUSED）。 */
    public static final String REFUSAL = "refusal";

    /** 命中停止序列。 */
    public static final String STOP_SEQUENCE = "stop_sequence";

    private StopReasons() {}
}
