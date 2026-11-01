package com.yuanyuan.product.domain.price;

import com.yuanyuan.common.Money;
import com.yuanyuan.product.api.PriceType;
import java.time.Instant;

/**
 * 一行价格（offer_price）。窗口 [startAt, endAt) 为半开区间，空表示不限；取价只看窗口与是否 CANCELED，不看其他 status
 * （status 由定时任务维护，只用于后台展示与发事件）。
 *
 * @param msrpVerifyStatus 仅 MSRP；VERIFIED 的 MSRP 窗口为核验有效期
 */
public record PriceLine(
        long id,
        PriceType type,
        Money amount,
        Instant startAt,
        Instant endAt,
        PriceStatus status,
        MsrpVerifyStatus msrpVerifyStatus) {

    public PriceWindow window() {
        return new PriceWindow(startAt, endAt);
    }

    public boolean canceled() {
        return status == PriceStatus.CANCELED;
    }

    /** 计价时刻可用：未取消且窗口包含 at。 */
    public boolean usableAt(Instant at) {
        return !canceled() && window().contains(at);
    }
}
