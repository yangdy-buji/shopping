package com.yuanyuan.spi.logistics;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/**
 * 查预计送达的条件（契约 1.4，cn-#126）。只到城市，不带详细地址与个人信息。
 *
 * @param from 寄件城市
 * @param to 收件城市
 * @param pickupAt 预计揽收时间
 * @param weightOz 计费重量（盎司，与 {@link Parcel} 同单位），可空
 */
public record DeliveryTimeRequest(Place from, Place to, Instant pickupAt, BigDecimal weightOz) {

    public DeliveryTimeRequest {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(pickupAt, "pickupAt");
    }

    /** 省与市的标准名称（如“浙江省”“杭州市”；直辖市两项都是“北京市”）。 */
    public record Place(String province, String city) {

        public Place {
            if (province == null || province.isBlank() || city == null || city.isBlank()) {
                throw new IllegalArgumentException("province and city are required");
            }
        }
    }
}
