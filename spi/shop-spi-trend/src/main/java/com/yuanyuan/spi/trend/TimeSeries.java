package com.yuanyuan.spi.trend;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/** 一个关键词在窗口内的时间序列（按时间升序）。 */
public record TimeSeries(String keyword, String region, MetricType metricType, List<Point> points) {

    public record Point(Instant at, double value) {
        public Point {
            Objects.requireNonNull(at, "at");
            if (!Double.isFinite(value)) {
                throw new IllegalArgumentException("point value must be finite");
            }
        }
    }

    public TimeSeries {
        Objects.requireNonNull(keyword, "keyword");
        Objects.requireNonNull(region, "region");
        Objects.requireNonNull(metricType, "metricType");
        points = points == null ? List.of() : List.copyOf(points);
        for (int i = 1; i < points.size(); i++) {
            if (points.get(i).at().isBefore(points.get(i - 1).at())) {
                throw new IllegalArgumentException("points must be in ascending time order");
            }
        }
    }
}
