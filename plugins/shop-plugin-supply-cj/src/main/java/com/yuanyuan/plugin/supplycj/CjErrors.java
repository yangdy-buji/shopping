package com.yuanyuan.plugin.supplycj;

import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.supply.SupplyReasons;
import java.time.Duration;
import java.util.Set;

/**
 * CJ 的错误 → {@link SpiException.Kind}（CJ API 2.0 错误码附录，2026-11-19 核对；以沙箱实测为准）。
 *
 * <ul>
 *   <li>HTTP 429 或 {@code 1600200} → RATE_LIMITED（带 retryAfter）；{@code 1600201}（额度用尽）、{@code 16900500}（积分不足）→ QUOTA_EXHAUSTED
 *   <li>{@code 1600014}（API 被停用：连续 30 天无交易）→ ACCOUNT_SUSPENDED
 *   <li>HTTP 401 / 403 或 {@code 1600001–1600008}、{@code 1600031}、{@code 1601000} → AUTH_FAILED（调用方先清令牌重试一次）
 *   <li>HTTP 5xx、{@code 1600000}（系统繁忙）、{@code 1600301}（CJ 侧读超时）：写操作 UNKNOWN_OUTCOME，查询 RETRYABLE；{@code 1600100}（接口下线）RETRYABLE
 *   <li>{@code 1603100}（订单不存在）→ INVALID_REQUEST（NOT_FOUND）；其余 → INVALID_REQUEST（不重试，平台开工单）
 * </ul>
 *
 * 异常消息只含操作名、HTTP 状态与 CJ 码，不含 CJ 的提示文本（可能回显收件信息）。
 */
final class CjErrors {

    static final int OK = 200;
    static final int RATE_LIMITED = 1600200;
    static final int QUOTA_USED_UP = 1600201;
    static final int POINTS_INSUFFICIENT = 16900500;
    static final int SUSPENDED = 1600014;
    static final int SYSTEM_BUSY = 1600000;
    static final int OFFLINE = 1600100;
    static final int READ_TIMED_OUT = 1600301;
    static final int ORDER_EXIST = 1603003;
    static final int ORDER_DELETE_FAILED = 1603002;
    static final int ORDER_NOT_FOUND = 1603100;
    static final int BALANCE_INSUFFICIENT = 1604000;
    static final Set<Integer> AUTH =
            Set.of(1600001, 1600002, 1600003, 1600004, 1600005, 1600006, 1600008, 1600030, 1600031, 1601000);

    private CjErrors() {}

    static boolean isAuth(int http, int code) {
        return http == 401 || http == 403 || AUTH.contains(code);
    }

    static SpiException classify(String op, int http, int code, Duration retryAfter, boolean write) {
        String what = "cj " + op + " failed: http " + http + " code " + code;
        if (http == 429 || code == RATE_LIMITED) {
            return SpiException.rateLimited(what, retryAfter == null ? Duration.ofSeconds(1) : retryAfter);
        }
        if (code == QUOTA_USED_UP || code == POINTS_INSUFFICIENT) {
            return SpiException.quotaExhausted(what);
        }
        if (code == SUSPENDED) {
            return SpiException.accountSuspended(what);
        }
        if (isAuth(http, code)) {
            return SpiException.authFailed(what);
        }
        if (code == OFFLINE) {
            return SpiException.retryable(what);
        }
        if (http >= 500 || code == SYSTEM_BUSY || code == READ_TIMED_OUT) {
            return write ? SpiException.unknownOutcome(what, null) : SpiException.retryable(what);
        }
        if (code == ORDER_NOT_FOUND) {
            return SpiException.invalidRequest(SupplyReasons.NOT_FOUND, what);
        }
        return SpiException.invalidRequest(what);
    }
}
