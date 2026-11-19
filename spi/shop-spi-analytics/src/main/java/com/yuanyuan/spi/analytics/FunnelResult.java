package com.yuanyuan.spi.analytics;

import java.util.List;
import java.util.Objects;

/** 漏斗查询结果：与 {@link FunnelQuery#steps()} 同序、同长度，每步为完成到该步的人数。 */
public record FunnelResult(List<Step> steps) {

    public FunnelResult {
        steps = List.copyOf(Objects.requireNonNull(steps, "steps"));
    }

    public record Step(String event, long count) {
        public Step {
            Objects.requireNonNull(event, "event");
            if (count < 0) {
                throw new IllegalArgumentException("count < 0");
            }
        }
    }
}
