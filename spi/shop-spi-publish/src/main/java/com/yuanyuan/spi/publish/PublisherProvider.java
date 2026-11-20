package com.yuanyuan.spi.publish;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.CapabilityProvider;
import com.yuanyuan.spi.SpiContract;
import com.yuanyuan.spi.SpiOperation;
import java.util.Optional;

/**
 * 社媒发布提供方（引流页「发布 SPI 与排期发布」）。一个提供方可覆盖多个平台（聚合服务），平台按「平台 → 当前启用的提供方」路由，换提供方不改帖子数据。
 *
 * <ul>
 *   <li>{@link #publish}：{@code req.idempotencyKey} = 变体 id；同一键重发返回同一帖子（提供方有幂等参数就带，没有就先按键查再发），
 *       不新建——这是平台「超时先查状态再决定是否重发」的落点；
 *   <li>{@link #status}：异步发布（视频、TikTok）轮询；
 *   <li>可选端口：{@link #metrics()}（METRICS）、{@link #delete()}（DELETE）、{@link #accountLink()}（ACCOUNT_LINK）。
 * </ul>
 *
 * <p>约定：外部调用前 {@code ctx.budget().acquire("post" / "status" / "metrics" …, 1)}；错误用 {@code SpiException.Kind}：429 →
 * RATE_LIMITED（带 retryAfter）；5xx 与连接失败 → RETRYABLE（连接没建立上用 notSent）；401 / 403 → AUTH_FAILED；提供方上没连接该账号 → BUSINESS_REJECTED
 * （原因码 {@link PublishReasons#ACCOUNT_NOT_LINKED}，平台据此换提供方）；提供方额度用完 → QUOTA_EXHAUSTED；写请求读超时 → UNKNOWN_OUTCOME；
 * 内容被拒是 {@link PublishOutcome.Rejected}（不是异常）。异常消息与结果不得含凭证与个人信息（API key 在请求头里，日志与异常不写请求头）。
 */
@SpiContract(capability = "publish", version = "1.0")
public interface PublisherProvider extends CapabilityProvider {

    /** 覆盖的平台、每个平台的能力与约束（静态，不带上下文）。 */
    PublisherProfile profile();

    /** 60 秒兜底（先查后发是两次请求）；运行时超时按 UNKNOWN_OUTCOME（可能已发出）。不开熔断：已发出的失败只在同一家重试，换家由 growth 按错误类别决定。 */
    @SpiOperation(timeoutMs = PublishTimeouts.PUBLISH_MS)
    PublishOutcome publish(CallContext ctx, PublishRequest req);

    @SpiOperation(timeoutMs = PublishTimeouts.READ_MS)
    PublishStatus status(CallContext ctx, ExternalPostRef ref);

    default Optional<MetricsPort> metrics() {
        return Optional.empty();
    }

    default Optional<DeletePort> delete() {
        return Optional.empty();
    }

    default Optional<AccountLinkPort> accountLink() {
        return Optional.empty();
    }
}
