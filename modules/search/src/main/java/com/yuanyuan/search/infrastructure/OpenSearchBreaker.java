package com.yuanyuan.search.infrastructure;

import com.yuanyuan.search.infrastructure.OpenSearchClient.OpenSearchUnavailableException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import java.time.Duration;
import java.util.function.Supplier;

/**
 * OpenSearch 查询熔断（非功能与安全基线 §4：1 分钟内失败率 50% 打开）。只包买家查询路径（搜索、联想）：
 * 写入与重建失败由事件重试，健康检查要如实反映状态，都不经过这里。打开时立即抛 {@link OpenSearchUnavailableException}，
 * 调用方按“不可用”走降级，不再占用 1 秒超时。
 */
public class OpenSearchBreaker {

    private final CircuitBreaker breaker;

    public OpenSearchBreaker(Duration window, float failureRatePercent, int minimumCalls, Duration openWait) {
        this.breaker = CircuitBreaker.of(
                "opensearch",
                CircuitBreakerConfig.custom()
                        .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.TIME_BASED)
                        .slidingWindowSize((int) Math.max(1, window.toSeconds()))
                        .failureRateThreshold(failureRatePercent)
                        .minimumNumberOfCalls(minimumCalls)
                        .waitDurationInOpenState(openWait)
                        .permittedNumberOfCallsInHalfOpenState(3)
                        .automaticTransitionFromOpenToHalfOpenEnabled(false)
                        .recordException(e -> e instanceof OpenSearchUnavailableException)
                        .build());
    }

    public <T> T call(Supplier<T> query) {
        try {
            return breaker.executeSupplier(query);
        } catch (CallNotPermittedException e) {
            throw new OpenSearchUnavailableException("circuit open");
        }
    }

    /** CLOSED / OPEN / HALF_OPEN（其余状态不使用）。 */
    public String state() {
        return breaker.getState().name();
    }

    /** 0 关闭、1 半开、2 打开（指标 shop_search_breaker_state）。 */
    public int stateCode() {
        return switch (breaker.getState()) {
            case OPEN, FORCED_OPEN -> 2;
            case HALF_OPEN -> 1;
            default -> 0;
        };
    }

    /** 测试用：回到关闭状态并清空窗口。 */
    public void reset() {
        breaker.reset();
    }
}
