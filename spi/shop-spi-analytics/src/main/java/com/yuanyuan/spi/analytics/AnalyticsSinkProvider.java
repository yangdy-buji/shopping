package com.yuanyuan.spi.analytics;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.CapabilityProvider;
import com.yuanyuan.spi.SpiContract;
import com.yuanyuan.spi.SpiOperation;
import java.util.List;
import java.util.Optional;

/**
 * 分析服务提供方（当前 PostHog；引流页「交易漏斗分析」：行为事件发给产品分析工具，订单与金额仍以自己的数据库为准）。
 *
 * <p>约定：
 *
 * <ul>
 *   <li>方法以 {@code CallContext} 为首参：采集凭证从 {@code ctx.credentials()} 取，服务地址等从 {@code ctx.settings()} 取；包不读进程环境变量。
 *   <li>一批最多 {@link AnalyticsLimits#MAX_BATCH} 条，超过抛 {@code INVALID_REQUEST} 且不发请求。重发同一事件（同一 {@code eventId}）提供方不得重复计数。
 *   <li>错误分类：429 → {@code RATE_LIMITED}（带 retry-after）；5xx、网络错误与超时 → {@code RETRYABLE}（采集按事件 id 去重，超时重发无害）；
 *       401 / 403 → {@code AUTH_FAILED}；额度用尽 → {@code QUOTA_EXHAUSTED}；提供方明确拒收的批 → {@link CaptureOutcome.Rejected}（不抛）。
 *   <li>事件属性只有平台白名单内的值，包不再加任何访客信息（IP、UA 等）；日志与异常消息不得输出属性值与访客标识。
 * </ul>
 */
@SpiContract(capability = "analytics", version = "1.0")
public interface AnalyticsSinkProvider extends CapabilityProvider {

    /** 批量采集。 */
    @SpiOperation(breaker = true, timeoutMs = AnalyticsLimits.CAPTURE_MS)
    CaptureOutcome capture(CallContext ctx, List<AnalyticsEvent> batch);

    /** 漏斗查询端口；不支持的提供方返回空。 */
    default Optional<FunnelQueryPort> funnels() {
        return Optional.empty();
    }
}
