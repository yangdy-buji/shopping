package com.yuanyuan.spi.instant;

import com.yuanyuan.common.Money;

/**
 * 取消（或试算）结果。
 *
 * @param cancelled 已取消；试算时表示现在可以取消
 * @param penalty 违约金；没有为 0 元，服务商没给为空
 * @param reason 不能取消时的原因（{@link InstantReasons}），能取消为空
 */
public record InstantCancelResult(boolean cancelled, Money penalty, String reason) {

    public InstantCancelResult {
        if (!cancelled && reason == null) {
            throw new IllegalArgumentException("reason is required when not cancelled");
        }
    }
}
