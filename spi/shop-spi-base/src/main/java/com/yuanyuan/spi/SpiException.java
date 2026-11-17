package com.yuanyuan.spi;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

/**
 * 提供方调用的统一错误分类：重试、告警、降级由平台按 {@link Kind} 处理。业务结果（已受理、被拒绝……）用返回值的密封类型表达，不靠异常；
 * 运行时边界把业务包抛出的其他异常一律转成本异常。消息给运维与日志看，不得含凭证与个人信息，也不直接展示给用户。
 */
public final class SpiException extends RuntimeException {

    /** 错误分类（取自供应链设计的九类）。 */
    public enum Kind {
        /** 可重试：指数退避重试。 */
        RETRYABLE,
        /** 限流（可带 retryAfter）：归还令牌、延迟重试。 */
        RATE_LIMITED,
        /** 额度耗尽：暂停批量调用到下个窗口。 */
        QUOTA_EXHAUSTED,
        /** 鉴权失败：刷新 token，仍失败则连接置为异常并告警。 */
        AUTH_FAILED,
        /** 账号冻结：连接冻结、告警、换提供方。 */
        ACCOUNT_SUSPENDED,
        /** 请求非法：不重试，生成异常工单。 */
        INVALID_REQUEST,
        /** 业务拒绝（带标准原因码，如 OUT_OF_STOCK）：按原因码走换源、通知或人工。 */
        BUSINESS_REJECTED,
        /** 结果未知（如读超时）：不盲目重试，先按外部单号对账再决定。 */
        UNKNOWN_OUTCOME,
        /** 不支持：走能力降级路径。 */
        UNSUPPORTED;

        /** 平台可以自动重试的分类。 */
        public boolean retryable() {
            return this == RETRYABLE || this == RATE_LIMITED;
        }
    }

    private final Kind kind;
    private final String reasonCode;
    private final Duration retryAfter;
    private final boolean notSent;

    public SpiException(Kind kind, String message) {
        this(kind, message, null, null, null);
    }

    public SpiException(Kind kind, String message, Throwable cause) {
        this(kind, message, null, null, cause);
    }

    private SpiException(Kind kind, String message, String reasonCode, Duration retryAfter, Throwable cause) {
        this(kind, message, reasonCode, retryAfter, cause, false);
    }

    private SpiException(
            Kind kind, String message, String reasonCode, Duration retryAfter, Throwable cause, boolean notSent) {
        super(message, cause);
        this.kind = Objects.requireNonNull(kind, "kind");
        this.reasonCode = reasonCode;
        this.retryAfter = retryAfter;
        this.notSent = notSent;
    }

    public static SpiException retryable(String message) {
        return new SpiException(Kind.RETRYABLE, message);
    }

    public static SpiException retryable(String message, Throwable cause) {
        return new SpiException(Kind.RETRYABLE, message, cause);
    }

    /** @param retryAfter 建议的等待时间，未知传 {@code null} */
    public static SpiException rateLimited(String message, Duration retryAfter) {
        return new SpiException(Kind.RATE_LIMITED, message, null, retryAfter, null);
    }

    public static SpiException quotaExhausted(String message) {
        return new SpiException(Kind.QUOTA_EXHAUSTED, message);
    }

    public static SpiException authFailed(String message) {
        return new SpiException(Kind.AUTH_FAILED, message);
    }

    public static SpiException accountSuspended(String message) {
        return new SpiException(Kind.ACCOUNT_SUSPENDED, message);
    }

    public static SpiException invalidRequest(String message) {
        return new SpiException(Kind.INVALID_REQUEST, message);
    }

    /**
     * 带契约原因码的请求非法（如支付契约的 {@code TOKEN_INVALID}、{@code STATE}、{@code WEBHOOK_SIGNATURE_INVALID}），平台按原因码翻译成
     * 对应的错误码（平台 SPI 计划 M5，变更 platform-spi #841）。
     */
    public static SpiException invalidRequest(String reasonCode, String message) {
        Objects.requireNonNull(reasonCode, "reasonCode");
        return new SpiException(Kind.INVALID_REQUEST, message, reasonCode, null, null);
    }

    /** @param reasonCode 契约定义的标准原因码，如 {@code OUT_OF_STOCK}、{@code ADDRESS_UNREACHABLE} */
    public static SpiException businessRejected(String reasonCode, String message) {
        Objects.requireNonNull(reasonCode, "reasonCode");
        return new SpiException(Kind.BUSINESS_REJECTED, message, reasonCode, null, null);
    }

    public static SpiException unknownOutcome(String message, Throwable cause) {
        return new SpiException(Kind.UNKNOWN_OUTCOME, message, cause);
    }

    /** @param operation 不支持的操作名，如 {@code cancel}、{@code updateAddress} */
    public static SpiException unsupported(String operation) {
        return new SpiException(Kind.UNSUPPORTED, "unsupported operation: " + operation);
    }

    /**
     * 运行时在发出请求之前就拒绝了（熔断打开、并发上限已满）：请求肯定没有到达外部系统，分类为 {@link Kind#RETRYABLE}，
     * 调用方可以放心换提供方、撤回「已提交」状态或稍后重试（平台 SPI 计划 W5-2）。
     */
    public static SpiException notSent(String message) {
        return notSent(message, null);
    }

    /** 同 {@link #notSent(String)}，带上运行时的原始异常。 */
    public static SpiException notSent(String message, Throwable cause) {
        return new SpiException(Kind.RETRYABLE, message, null, null, cause, true);
    }

    public Kind kind() {
        return kind;
    }

    /** 请求没有发出（见 {@link #notSent(String)}）；其余异常（含超时）都可能已经发出。 */
    public boolean notSent() {
        return notSent;
    }

    /** {@link Kind#BUSINESS_REJECTED} 与带原因码的 {@link Kind#INVALID_REQUEST} 的标准原因码。 */
    public Optional<String> reasonCode() {
        return Optional.ofNullable(reasonCode);
    }

    /** {@link Kind#RATE_LIMITED} 的建议等待时间。 */
    public Optional<Duration> retryAfter() {
        return Optional.ofNullable(retryAfter);
    }
}
