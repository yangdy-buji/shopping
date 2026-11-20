package com.yuanyuan.testplugin.publishmemory;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.publish.AccountLinkPort;
import com.yuanyuan.spi.publish.AspectRatio;
import com.yuanyuan.spi.publish.CostModel;
import com.yuanyuan.spi.publish.DailyCap;
import com.yuanyuan.spi.publish.DeletePort;
import com.yuanyuan.spi.publish.ExternalPostRef;
import com.yuanyuan.spi.publish.MetricsPort;
import com.yuanyuan.spi.publish.Platform;
import com.yuanyuan.spi.publish.PlatformProfile;
import com.yuanyuan.spi.publish.PostFormat;
import com.yuanyuan.spi.publish.PostMetrics;
import com.yuanyuan.spi.publish.PublishCapability;
import com.yuanyuan.spi.publish.PublishOutcome;
import com.yuanyuan.spi.publish.PublishReasons;
import com.yuanyuan.spi.publish.PublishRequest;
import com.yuanyuan.spi.publish.PublishStatus;
import com.yuanyuan.spi.publish.PublisherProfile;
import com.yuanyuan.spi.publish.PublisherProvider;
import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 内存发布提供方 {@code memory}（社媒发布契约 G3 的参照实现）：帖子按幂等键记在实例里。连接参数 {@code fault}：CONTENT_REJECTED、RATE_LIMITED、
 * SERVER_ERROR、AUTH_FAILED、NOT_LINKED、READ_TIMEOUT（模拟对应结果，不真的等待）。
 */
public class InMemoryPublisher implements PublisherProvider {

    public static final String CODE = "memory";
    private static final AtomicLong CALLS = new AtomicLong();

    static final PublisherProfile PROFILE = new PublisherProfile(
            List.of(
                    new PlatformProfile(
                            Platform.PINTEREST,
                            Set.of(PostFormat.IMAGE),
                            500,
                            1,
                            Set.of(AspectRatio.PORTRAIT_2_3),
                            true,
                            false,
                            false,
                            DailyCap.of(50),
                            CostModel.subscription()),
                    new PlatformProfile(
                            Platform.X,
                            Set.of(PostFormat.TEXT, PostFormat.IMAGE),
                            280,
                            4,
                            Set.of(AspectRatio.SQUARE_1_1),
                            true,
                            false,
                            false,
                            DailyCap.of(0),
                            new CostModel(Money.usd("0.015"), Money.usd("0.20")))),
            EnumSet.of(
                    PublishCapability.METRICS,
                    PublishCapability.DELETE,
                    PublishCapability.ACCOUNT_LINK,
                    PublishCapability.MULTI_PLATFORM));

    private record Post(String id, Platform platform, boolean deleted) {}

    private final Map<String, Post> byKey = new ConcurrentHashMap<>();
    private final Map<String, Post> byId = new ConcurrentHashMap<>();
    private final AtomicLong seq = new AtomicLong();

    public static long calls() {
        return CALLS.get();
    }

    public long created() {
        return byKey.size();
    }

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(CODE, "In-memory publisher", "1.0", PROFILE.capabilityNames());
    }

    @Override
    public HealthStatus health(CallContext ctx) {
        return HealthStatus.up(ctx.clock().instant());
    }

    @Override
    public PublisherProfile profile() {
        return PROFILE;
    }

    @Override
    public PublishOutcome publish(CallContext ctx, PublishRequest req) {
        ctx.budget().acquire("post", 1);
        CALLS.incrementAndGet();
        switch (ctx.setting("fault").orElse("")) {
            case "CONTENT_REJECTED" -> {
                return new PublishOutcome.Rejected(PublishReasons.CONTENT_REJECTED, "memory: content rejected");
            }
            case "RATE_LIMITED" -> throw SpiException.rateLimited("memory: 429", Duration.ofSeconds(5));
            case "SERVER_ERROR" -> throw SpiException.retryable("memory: 503");
            case "AUTH_FAILED" -> throw SpiException.authFailed("memory: 401");
            case "NOT_LINKED" ->
                throw SpiException.businessRejected(PublishReasons.ACCOUNT_NOT_LINKED, "memory: account not linked");
            case "READ_TIMEOUT" -> throw SpiException.unknownOutcome("memory: read timeout", null);
            default -> {}
        }
        Post p = byKey.computeIfAbsent(req.idempotencyKey(), k -> {
            Post n = new Post("m" + seq.incrementAndGet(), req.platform(), false);
            byId.put(n.id(), n);
            return n;
        });
        return new PublishOutcome.Published(
                new ExternalPostRef(p.id(), p.platform()), "https://social.example.com/" + p.id(), p.id());
    }

    @Override
    public PublishStatus status(CallContext ctx, ExternalPostRef ref) {
        Post p = byId.get(ref.id());
        if (p == null) {
            return PublishStatus.notFound();
        }
        return p.deleted()
                ? new PublishStatus(PublishStatus.State.DELETED, null, null, null, null, null)
                : PublishStatus.published("https://social.example.com/" + p.id(), p.id());
    }

    @Override
    public Optional<MetricsPort> metrics() {
        return Optional.of((ctx, ref) -> byId.containsKey(ref.id())
                ? Optional.of(new PostMetrics(100, 10, 3, 2, ctx.clock().instant()))
                : Optional.empty());
    }

    @Override
    public Optional<DeletePort> delete() {
        return Optional.of(
                (ctx, ref) -> byId.computeIfPresent(ref.id(), (k, p) -> new Post(p.id(), p.platform(), true)));
    }

    @Override
    public Optional<AccountLinkPort> accountLink() {
        return Optional.of(new AccountLinkPort() {
            @Override
            public ConnectLink connectLink(CallContext ctx, ConnectRequest request) {
                return new ConnectLink(
                        "https://connect.example.com/"
                                + request.platform().name().toLowerCase(),
                        null);
            }

            @Override
            public List<LinkedAccount> linkedAccounts(CallContext ctx) {
                return List.of(new LinkedAccount(Platform.PINTEREST, "tck-account", "vsmall", "VSmall", false));
            }
        });
    }
}
