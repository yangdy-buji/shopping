package com.yuanyuan.common.pii;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import net.logstash.logback.argument.StructuredArguments;
import net.logstash.logback.encoder.LogstashEncoder;
import net.logstash.logback.mask.MaskingJsonGeneratorDecorator;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/** 端到端校验 JSON 日志编码器的掩码：字段名掩码 + 消息体兜底扫描。 */
class PiiLogValueMaskerTest {

    @Test
    void jsonLogOutputIsMasked() {
        LoggerContext ctx = (LoggerContext) LoggerFactory.getILoggerFactory();
        LogstashEncoder encoder = new LogstashEncoder();
        encoder.setContext(ctx);
        MaskingJsonGeneratorDecorator decorator = new MaskingJsonGeneratorDecorator();
        decorator.addValueMasker(new PiiLogValueMasker());
        decorator.start();
        encoder.addDecorator(decorator);
        encoder.start();

        Logger logger = ctx.getLogger("pii-test");
        ILoggingEvent event = new ch.qos.logback.classic.spi.LoggingEvent(
                Logger.FQCN,
                logger,
                ch.qos.logback.classic.Level.INFO,
                "login failed for jane.doe@example.com from 415-555-0123 {}",
                null,
                new Object[] {StructuredArguments.entries(Map.of("email", "bob@example.com", "orderNo", "P2610300012"))
                });

        String json = new String(encoder.encode(event), StandardCharsets.UTF_8);
        assertThat(json)
                .doesNotContain("jane.doe@example.com", "bob@example.com", "555-0123")
                .contains("j***@example.com", "b***@example.com", "P2610300012");
    }
}
