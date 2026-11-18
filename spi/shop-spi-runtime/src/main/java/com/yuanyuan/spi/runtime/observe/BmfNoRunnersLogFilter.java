package com.yuanyuan.spi.runtime.observe;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import org.slf4j.Marker;

/**
 * 去掉 bmf 执行器对「没有命中任何实现」的逐次 WARN（{@code BMF.SPI_TRACE_LOGGER} 的 {@code No Runners found for request …}，平台 SPI 计划 R3）。
 * 业务扩展大多数调用本来就没有命中实现（如普通商品行没有拣货指引），每次一条 WARN 会淹没日志；同一日志器上的其他记录（提供方与业务扩展的超时
 * {@code EXT_INVOKE_TIMEOUT} 等）照常输出。在 logback-spring.xml 里登记。
 */
public final class BmfNoRunnersLogFilter extends TurboFilter {

    static final String LOGGER = "BMF.SPI_TRACE_LOGGER";
    static final String NO_RUNNERS = "No Runners found";

    @Override
    public FilterReply decide(Marker marker, Logger logger, Level level, String format, Object[] params, Throwable t) {
        if (logger != null && format != null && LOGGER.equals(logger.getName()) && format.startsWith(NO_RUNNERS)) {
            return FilterReply.DENY;
        }
        return FilterReply.NEUTRAL;
    }
}
