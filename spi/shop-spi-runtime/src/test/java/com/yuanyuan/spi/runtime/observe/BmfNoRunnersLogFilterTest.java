package com.yuanyuan.spi.runtime.observe;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.core.spi.FilterReply;
import org.junit.jupiter.api.Test;

class BmfNoRunnersLogFilterTest {

    @Test
    void dropsOnlyTheNoRunnersWarningOfTheBmfTraceLogger() {
        LoggerContext ctx = new LoggerContext();
        BmfNoRunnersLogFilter f = new BmfNoRunnersLogFilter();
        assertThat(f.decide(
                        null,
                        ctx.getLogger("BMF.SPI_TRACE_LOGGER"),
                        Level.WARN,
                        "No Runners found for request {}",
                        null,
                        null))
                .isEqualTo(FilterReply.DENY);
        assertThat(f.decide(
                        null,
                        ctx.getLogger("BMF.SPI_TRACE_LOGGER"),
                        Level.WARN,
                        "EXT_INVOKE_TIMEOUT {}#{} in plugin {} after {}ms for request {}",
                        null,
                        null))
                .isEqualTo(FilterReply.NEUTRAL);
        assertThat(f.decide(null, ctx.getLogger("other"), Level.WARN, "No Runners found for request {}", null, null))
                .isEqualTo(FilterReply.NEUTRAL);
    }
}
