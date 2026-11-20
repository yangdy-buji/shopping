package com.yuanyuan.testplugin.publishmemory;

import com.yuanyuan.spi.CallBudget;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.tck.publish.PublisherProviderTck;
import java.util.Map;

/** 内存发布提供方的契约测试（G3 验收：TCK 能对一个内存实现跑通，场景全部可模拟，没有用例跳过）。 */
class InMemoryPublisherTckTest extends PublisherProviderTck {

    private Map<String, String> settings = Map.of();

    @Override
    public CallContext publishContext(CallBudget budget) {
        return callContext(Map.of("apiKey", secret()), settings, budget);
    }

    @Override
    public boolean simulate(Scenario scenario) {
        settings = scenario == Scenario.OK ? Map.of() : Map.of("fault", scenario.name());
        return true;
    }

    @Override
    public long externalRequests() {
        return InMemoryPublisher.calls();
    }

    @Override
    public long createdPosts() {
        return ((InMemoryPublisher) publisher()).created();
    }

    @Override
    public String secret() {
        return "tck-memory-secret";
    }
}
