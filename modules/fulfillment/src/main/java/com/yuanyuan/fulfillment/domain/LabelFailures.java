package com.yuanyuan.fulfillment.domain;

import com.yuanyuan.fulfillment.api.LabelFailReason;
import java.time.Duration;

/**
 * 打单失败分类（履约“自动打单与自动发货”：购买面单失败自动重试 3 次，仍失败转入人工打单队列）。
 * 可重试：余额不足、渠道异常（退避 5 / 15 分钟）；不可重试（立即进人工队列，自动打单不再扫描）：地址无效、缺重量、无箱规、无可用服务、承运商拒收、配送限制。
 */
public final class LabelFailures {

    public static final int MAX_ATTEMPTS = 3;

    private LabelFailures() {}

    /** 渠道拒绝原因（CHANNEL_LOGISTICS_LABEL_REJECTED details.reason）→ 失败原因。 */
    public static LabelFailReason fromChannelReason(String reason) {
        if (reason == null) {
            return LabelFailReason.CARRIER_REJECTED;
        }
        return switch (reason) {
            case "INSUFFICIENT_BALANCE" -> LabelFailReason.INSUFFICIENT_BALANCE;
            case "ADDRESS_INVALID" -> LabelFailReason.ADDRESS_INVALID;
            case "NO_RATE" -> LabelFailReason.NO_RATE;
            default -> LabelFailReason.CARRIER_REJECTED;
        };
    }

    public static boolean retryable(LabelFailReason r) {
        return r == LabelFailReason.INSUFFICIENT_BALANCE || r == LabelFailReason.PROVIDER_ERROR;
    }

    /** 第 attempts 次失败后的退避；超过上限返回 null（转人工队列）。 */
    public static Duration backoff(int attempts) {
        if (attempts >= MAX_ATTEMPTS) {
            return null;
        }
        return attempts <= 1 ? Duration.ofMinutes(5) : Duration.ofMinutes(15);
    }
}
