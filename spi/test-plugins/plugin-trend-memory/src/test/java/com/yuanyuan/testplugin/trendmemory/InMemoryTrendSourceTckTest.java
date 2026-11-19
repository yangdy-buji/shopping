package com.yuanyuan.testplugin.trendmemory;

import com.yuanyuan.spi.CallBudget;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.tck.trend.TrendSourceProviderTck;
import java.util.Map;

/** 内存热度来源的契约测试（X1 验收：TCK 能对一个内存实现跑通，故障全部可模拟，没有用例跳过）。 */
class InMemoryTrendSourceTckTest extends TrendSourceProviderTck {

    private Map<String, String> settings = Map.of();

    @Override
    public CallContext trendContext(CallBudget budget) {
        return callContext(Map.of(), settings, budget);
    }

    @Override
    public boolean simulate(Scenario scenario) {
        settings = switch (scenario) {
            case OK -> Map.of();
            case RATE_LIMITED -> Map.of("fault", "RATE_LIMITED");
            case SERVER_ERROR -> Map.of("fault", "SERVER_ERROR");
            case AUTH_FAILED -> Map.of("fault", "AUTH_FAILED");
        };
        return true;
    }

    @Override
    public long externalRequests() {
        return InMemoryTrendSource.calls();
    }
}
