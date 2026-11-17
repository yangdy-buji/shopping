package com.yuanyuan.spi.runtime;

import com.yuanyuan.bmf.core.InvocationException;
import com.yuanyuan.spi.SpiException;
import java.util.Locale;

/**
 * 运行时边界的异常翻译（SPI 规范页「第二层：故障隔离 → 异常兜底」，平台 SPI 计划 R1、W5-2）：
 *
 * <table>
 *   <tr><th>bmf / 实现抛出的</th><th>提供方调用</th><th>业务扩展调用</th></tr>
 *   <tr><td>TIMEOUT</td><td colspan="2">{@code UNKNOWN_OUTCOME}（请求可能已发出，先对账再决定）</td></tr>
 *   <tr><td>REJECTED（熔断打开、并发上限）</td><td colspan="2">{@link SpiException#notSent}（{@code RETRYABLE}，请求未发出）</td></tr>
 *   <tr><td>实现抛的 {@link SpiException}</td><td colspan="2">原样（分类由包决定）</td></tr>
 *   <tr><td>实现抛的其他运行时异常</td><td>{@code UNKNOWN_OUTCOME}</td><td>原样（业务扩展的失败策略由 R3 的扩展点声明处理）</td></tr>
 *   <tr><td>{@link Error}（类找不到、栈溢出……）</td><td colspan="2">{@code UNKNOWN_OUTCOME}</td></tr>
 * </table>
 * 消息只含扩展点 code 与异常类名，不含业务包的原始消息（可能带个人信息），原异常在 cause 里。
 */
public final class SpiExceptions {

    private SpiExceptions() {}

    /** 提供方调用。 */
    public static SpiException forProvider(Throwable error, String operation) {
        if (error instanceof SpiException se) {
            return se;
        }
        if (error instanceof InvocationException ie) {
            return switch (ie.kind()) {
                case TIMEOUT -> SpiException.unknownOutcome("timed out: " + operation, ie);
                case REJECTED -> notSent(ie, operation);
                case FAILED ->
                    ie.getCause() == null
                            ? SpiException.unknownOutcome("failed: " + operation, ie)
                            : forProvider(ie.getCause(), operation);
            };
        }
        return SpiException.unknownOutcome("unexpected " + error.getClass().getName() + " in " + operation, error);
    }

    /** 业务扩展调用：返回要抛出的异常（运行时异常原样）。 */
    public static RuntimeException forExtension(Throwable error, String operation) {
        if (error instanceof InvocationException ie) {
            return switch (ie.kind()) {
                case TIMEOUT -> SpiException.unknownOutcome("timed out: " + operation, ie);
                case REJECTED -> notSent(ie, operation);
                case FAILED -> ie.getCause() == null ? ie : forExtension(ie.getCause(), operation);
            };
        }
        if (error instanceof RuntimeException re) {
            return re;
        }
        return SpiException.unknownOutcome("unexpected " + error.getClass().getName() + " in " + operation, error);
    }

    /** 指标的 outcome 标签：success、timeout、rejected，其余为异常分类的小写（如 retryable、business_rejected）。 */
    public static String outcome(Throwable error) {
        if (error == null) {
            return "success";
        }
        if (error instanceof InvocationException ie) {
            return switch (ie.kind()) {
                case TIMEOUT -> "timeout";
                case REJECTED -> "rejected";
                case FAILED -> ie.getCause() instanceof SpiException se ? kind(se) : "failed";
            };
        }
        if (error instanceof SpiException se) {
            if (se.notSent()) {
                return "rejected";
            }
            return se.getCause() instanceof InvocationException ie && ie.kind() == InvocationException.Kind.TIMEOUT
                    ? "timeout"
                    : kind(se);
        }
        return "failed";
    }

    private static String kind(SpiException se) {
        return se.kind().name().toLowerCase(Locale.ROOT);
    }

    private static SpiException notSent(InvocationException ie, String operation) {
        return SpiException.notSent("rejected before sending: " + operation + " (" + reason(ie) + ")", ie);
    }

    private static String reason(InvocationException ie) {
        String m = ie.getMessage();
        int colon = m == null ? -1 : m.lastIndexOf(": ");
        return colon < 0 ? "rejected" : m.substring(colon + 2);
    }
}
