package com.yuanyuan.spi.trend;

import com.yuanyuan.spi.CapabilityProvider;
import com.yuanyuan.spi.SpiContract;
import java.util.Optional;

/**
 * 热度来源提供方（选品页「热度来源 SPI」）。每个来源只实现自己支持的端口，并在 {@link #profile()} 里声明能力（{@link TrendProfileValidator}
 * 校验声明与端口一致）。
 *
 * <ul>
 *   <li>{@link #discover()}：发现新热点（不带关键词），分页到游标为空；
 *   <li>{@link #verify()}：对给定关键词做二次验证（佐证来源数）；
 *   <li>{@link #series()}：时间序列（增长与持续性）；
 *   <li>{@link #inbound()}：不能主动拉取的来源（供应商推送、运营导入）把载荷解析成信号，鉴权与去重由平台做。
 * </ul>
 *
 * <p>约定：外部调用前 {@code ctx.budget().acquire(操作, 单位)}（单位按 {@link QuotaModel}）；错误用 {@code SpiException.Kind}：429 →
 * RATE_LIMITED、5xx 与连接失败 → RETRYABLE、401 / 403 → AUTH_FAILED、配额用完 → QUOTA_EXHAUSTED、其余 4xx → INVALID_REQUEST。
 * 信号与异常消息不得含个人信息与凭证（API key 常在查询串里：日志与异常不写 URL）。
 */
@SpiContract(capability = "trend", version = "1.0")
public interface TrendSourceProvider extends CapabilityProvider {

    /** 热度来源特有的声明（静态，不带上下文）；加载与建来源配置时校验。 */
    TrendSourceProfile profile();

    default Optional<DiscoverPort> discover() {
        return Optional.empty();
    }

    default Optional<VerifyPort> verify() {
        return Optional.empty();
    }

    default Optional<SeriesPort> series() {
        return Optional.empty();
    }

    default Optional<InboundPort> inbound() {
        return Optional.empty();
    }
}
