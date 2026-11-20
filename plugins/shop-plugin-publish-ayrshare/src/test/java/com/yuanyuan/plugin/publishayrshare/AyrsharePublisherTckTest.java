package com.yuanyuan.plugin.publishayrshare;

import com.yuanyuan.spi.CallBudget;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.tck.publish.PublisherProviderTck;
import com.yuanyuan.spi.tck.tax.TaxStubServer;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;

/** Ayrshare 包通过发布 TCK（平台 SPI 计划 G3）：「Ayrshare」是进程内录制服务器（{@link AyrshareStub}），七个场景都可模拟，不调用真实接口。 */
class AyrsharePublisherTckTest extends PublisherProviderTck {

    static final String KEY = "tck-secret-ayrshare-key";

    private final TaxStubServer server = new TaxStubServer();
    private final AyrshareStub stub = new AyrshareStub();

    @AfterAll
    void stop() {
        server.close();
    }

    @Override
    public CallContext publishContext(CallBudget budget) {
        return callContext(
                Map.of("apiKey", KEY),
                Map.of(
                        "base-url",
                        server.baseUrl() + "/api",
                        "timeout-ms",
                        "700",
                        "connect-url",
                        "https://app.example.com/social"),
                budget);
    }

    @Override
    public boolean simulate(Scenario scenario) {
        stub.scenario = scenario;
        server.respondWith(stub::respond);
        return true;
    }

    @Override
    public long externalRequests() {
        return server.requests().size();
    }

    @Override
    public long createdPosts() {
        return stub.posts.size();
    }

    @Override
    public String secret() {
        return KEY;
    }

    @Override
    public String accountRef() {
        return "pinterest";
    }
}
