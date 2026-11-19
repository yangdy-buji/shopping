package com.yuanyuan.spi.analytics;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;

/**
 * 漏斗查询端口（平台 SPI 计划 K3 留给 K2：管理后台「流量分析」页的漏斗卡片，平台按天缓存）。查询通常要另一种凭证（PostHog 是个人 API key 与项目 id，
 * 与采集用的项目 key 不同），凭证不齐时抛 {@code AUTH_FAILED}。
 */
public interface FunnelQueryPort {

    /** 不经熔断：查询失败只影响报表卡片，不应让采集跟着熔断。 */
    @SpiOperation(timeoutMs = AnalyticsLimits.QUERY_MS)
    FunnelResult funnel(CallContext ctx, FunnelQuery query);
}
