package com.yuanyuan.plugin.messagingaliyunsms;

import com.yuanyuan.spi.tck.messaging.MessagingProviderTck;
import com.yuanyuan.spi.tck.tax.TaxStubServer;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Response;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;

/** 阿里云短信包通过消息契约 TCK（中国站 cn-#27）：「供应商」是按 Dysmsapi 线格式应答的本地桩，不调用阿里云、不需要真实 AccessKey。 */
class AliyunSmsMessagingProviderTckTest extends MessagingProviderTck {

    private final TaxStubServer stub = new TaxStubServer();
    private final AtomicInteger delivered = new AtomicInteger();
    private volatile Scenario scenario = Scenario.OK;

    @AfterAll
    void stopStub() {
        stub.close();
    }

    @Override
    protected Map<String, String> settings() {
        Map<String, String> s = new LinkedHashMap<>();
        // 连不上：指向没有监听的端口
        s.put("endpoint", scenario == Scenario.UNREACHABLE ? "http://127.0.0.1:1" : stub.baseUrl());
        s.put("sign-name", "TCK签名");
        s.put("templates", SMS_TEMPLATE + ":SMS_000001");
        s.put("timeout-ms", "2000");
        return s;
    }

    @Override
    protected Map<String, String> credentials() {
        return Map.of("accessKeyId", "tck-key-id", "accessKeySecret", "tck-key-secret");
    }

    @Override
    protected void simulate(Scenario s) {
        scenario = s;
        stub.respondWith(r -> switch (scenario) {
            case OK -> {
                delivered.incrementAndGet();
                yield Response.json(
                        200,
                        "{\"Message\":\"OK\",\"RequestId\":\"req-1\",\"BizId\":\"900619746936498440^0\",\"Code\":\"OK\"}");
            }
            // 阿里云对号码不合法回 200 + 错误码；Message 回显号码，包不得带出
            case REJECTED ->
                Response.json(
                        200,
                        "{\"Message\":\"" + SMS_RECIPIENT
                                + " invalid\",\"RequestId\":\"req-2\",\"Code\":\"isv.MOBILE_NUMBER_ILLEGAL\"}");
            case TEMPORARY ->
                Response.json(400, "{\"Message\":\"Throttling\",\"RequestId\":\"req-3\",\"Code\":\"Throttling.User\"}");
            case AUTH_FAILED ->
                Response.json(
                        404,
                        "{\"Message\":\"Specified access key is not found.\",\"RequestId\":\"req-4\",\"Code\":\"InvalidAccessKeyId.NotFound\"}");
            case UNREACHABLE -> Response.json(500, "{}");
        });
    }

    @Override
    protected int deliveredCount() {
        return delivered.get();
    }

    @Override
    protected int contactCount() {
        return stub.requests().size();
    }
}
