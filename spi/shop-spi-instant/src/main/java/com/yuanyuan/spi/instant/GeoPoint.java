package com.yuanyuan.spi.instant;

import java.math.BigDecimal;
import java.util.Objects;

/** GCJ-02 坐标（腾讯、高德坐标系）。买家与骑手的坐标是个人信息，{@link #toString()} 不输出。 */
public record GeoPoint(BigDecimal longitude, BigDecimal latitude) {

    public GeoPoint {
        Objects.requireNonNull(longitude, "longitude");
        Objects.requireNonNull(latitude, "latitude");
        if (longitude.abs().compareTo(BigDecimal.valueOf(180)) > 0
                || latitude.abs().compareTo(BigDecimal.valueOf(90)) > 0) {
            throw new IllegalArgumentException("coordinates out of range");
        }
    }

    @Override
    public String toString() {
        return "GeoPoint[***]";
    }
}
