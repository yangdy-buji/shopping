package com.yuanyuan.plugin.aiclaude;

import com.yuanyuan.spi.tck.ai.AiModelProviderTck;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Request;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Response;
import java.time.Duration;
import java.util.Map;

/** Claude 包通过 AI 契约 TCK（平台 SPI 计划 N1）：「模型服务」按 Claude API 的样例应答（本地桩，不调用真实接口，不需要 key）。 */
class ClaudeAiModelProviderTckTest extends AiModelProviderTck {

    private ClaudeStub stub;

    @Override
    protected Map<String, String> settings(String baseUrl, Duration timeout) {
        return Map.of("base-url", baseUrl, "timeout-ms", String.valueOf(timeout.toMillis()));
    }

    @Override
    protected Map<String, String> credentials() {
        return Map.of("apiKey", "sk-ant-tck-not-a-real-key");
    }

    @Override
    protected Response respond(Request r, Scenario s) {
        if (stub == null) {
            stub = new ClaudeStub(server().baseUrl());
        }
        return stub.respond(r, s);
    }

    @Override
    protected boolean systemPromptCacheMarked(Request r) {
        return r.body().contains("\"cache_control\"");
    }
}
