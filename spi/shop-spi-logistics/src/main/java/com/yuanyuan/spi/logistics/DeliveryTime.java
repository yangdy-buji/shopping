package com.yuanyuan.spi.logistics;

import java.time.Instant;
import java.util.Objects;

/**
 * 承运商给出的预计送达（契约 1.4，cn-#126）。
 *
 * @param carrierCode 平台标准承运商码（如 SF）
 * @param serviceCode 承运商的产品代码，可空
 * @param earliest 最早送达
 * @param latest 最晚送达，不早于 {@code earliest}；只有一个时间时两者相同
 */
public record DeliveryTime(String carrierCode, String serviceCode, Instant earliest, Instant latest) {

    public DeliveryTime {
        Objects.requireNonNull(carrierCode, "carrierCode");
        Objects.requireNonNull(earliest, "earliest");
        Objects.requireNonNull(latest, "latest");
        if (latest.isBefore(earliest)) {
            throw new IllegalArgumentException("latest is before earliest");
        }
    }
}
