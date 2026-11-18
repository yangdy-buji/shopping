package com.yuanyuan.plugin.messagingsmtp;

import com.yuanyuan.spi.tck.messaging.MessagingProviderTck;
import com.yuanyuan.spi.tck.messaging.SmtpStubServer;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;

/** SMTP 包通过消息契约 TCK（平台 SPI 计划 M1）：「供应商」是 TCK 的脚本化 SMTP 服务器。 */
class SmtpMessagingProviderTckTest extends MessagingProviderTck {

    private final SmtpStubServer smtp = new SmtpStubServer();
    private volatile Scenario scenario = Scenario.OK;

    @AfterAll
    void stopSmtp() {
        smtp.close();
    }

    @Override
    protected Map<String, String> settings() {
        Map<String, String> s = new LinkedHashMap<>();
        s.put("host", smtp.host());
        s.put("port", String.valueOf(smtp.port()));
        s.put("from", "TCK <tck@x.test>");
        s.put("connect-timeout-ms", "1000");
        s.put("read-timeout-ms", "2000");
        s.put("write-timeout-ms", "2000");
        // 鉴权场景：连接要求鉴权，服务器声明 AUTH 后一律回 535
        s.put("auth", String.valueOf(scenario == Scenario.AUTH_FAILED));
        s.put("username", scenario == Scenario.AUTH_FAILED ? "tck-user" : "");
        return s;
    }

    @Override
    protected Map<String, String> credentials() {
        return Map.of("password", "tck-password");
    }

    @Override
    protected void simulate(Scenario s) {
        scenario = s;
        smtp.start();
        smtp.reset();
        switch (s) {
            case REJECTED -> smtp.rcptTo(550);
            case TEMPORARY -> smtp.dataEnd(454);
            case UNREACHABLE -> smtp.stop();
            case AUTH_FAILED -> smtp.requireAuth(true);
            default -> {
                // OK
            }
        }
    }

    @Override
    protected int deliveredCount() {
        return smtp.accepted().size();
    }

    @Override
    protected int contactCount() {
        return smtp.connections();
    }
}
