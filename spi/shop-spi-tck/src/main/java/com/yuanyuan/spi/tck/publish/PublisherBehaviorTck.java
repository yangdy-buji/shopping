package com.yuanyuan.spi.tck.publish;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.yuanyuan.spi.CallBudget;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.publish.AccountLinkPort;
import com.yuanyuan.spi.publish.AspectRatio;
import com.yuanyuan.spi.publish.ExternalPostRef;
import com.yuanyuan.spi.publish.MediaItem;
import com.yuanyuan.spi.publish.Platform;
import com.yuanyuan.spi.publish.PostMetrics;
import com.yuanyuan.spi.publish.PublishCapability;
import com.yuanyuan.spi.publish.PublishOutcome;
import com.yuanyuan.spi.publish.PublishProfileValidator;
import com.yuanyuan.spi.publish.PublishReasons;
import com.yuanyuan.spi.publish.PublishRequest;
import com.yuanyuan.spi.publish.PublishStatus;
import com.yuanyuan.spi.publish.PublisherProvider;
import com.yuanyuan.spi.tck.trend.CountingBudget;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/**
 * 社媒发布契约的行为用例（平台 SPI 计划 G3 步骤 1；引流页「幂等与重试」）。写成接口里的 {@code default @Test}，接入包经
 * {@link PublisherProviderTck}（另带产物检查）、没有产物的测试实现直接实现本接口。
 *
 * <p>用例：声明自洽；同一幂等键重发返回同一帖子（外部只建一条）；发出后能查到；内容被拒是 {@code Rejected}（不是异常）；429 → RATE_LIMITED 带 retryAfter；
 * 5xx → RETRYABLE；401 → AUTH_FAILED；提供方上没连接该账号 → BUSINESS_REJECTED + ACCOUNT_NOT_LINKED（平台据此换提供方）；写请求读超时 →
 * UNKNOWN_OUTCOME；预算不足不发请求（QUOTA_EXHAUSTED）；失败与结果不含凭证；声明了 METRICS / DELETE / ACCOUNT_LINK 的端口可用；health 不访问外部。
 * 实现方用 {@link #simulate} 切换外部服务的场景，做不到的返回 false（用例跳过；目标是 0 跳过）。
 */
public interface PublisherBehaviorTck {

    /** 外部服务要模拟的场景。 */
    enum Scenario {
        /** 正常应答（发帖、查状态、指标、删帖、账号列表）。 */
        OK,
        /** 内容被平台拒绝（违规或格式不符）。 */
        CONTENT_REJECTED,
        /** 429，带 retry-after。 */
        RATE_LIMITED,
        /** 5xx。 */
        SERVER_ERROR,
        /** 401（API key 无效）。 */
        AUTH_FAILED,
        /** 提供方上没有连接该平台账号。 */
        NOT_LINKED,
        /** 应答慢于连接参数 timeout-ms（实现方把 timeout-ms 设短）。 */
        READ_TIMEOUT
    }

    AtomicLong KEYS = new AtomicLong(System.nanoTime() % 1_000_000_000L);

    // ---------------------------------------------------------------- 实现方交出

    PublisherProvider publisher();

    /** 指向模拟外部服务的上下文，预算用给定的替身。 */
    CallContext publishContext(CallBudget budget);

    /** 切换外部服务场景；做不到返回 false。 */
    boolean simulate(Scenario scenario);

    /** 外部服务收到的请求数。 */
    long externalRequests();

    /** 外部服务上实际新建的帖子数（同一幂等键只算一次时等于不同键的个数）。 */
    long createdPosts();

    /** 上下文里的凭证明文（用于检查异常与结果不含它）。 */
    String secret();

    /** 提供方侧的账号引用（OK 场景下已连接）。 */
    default String accountRef() {
        return "tck-account";
    }

    /** 被测平台（缺省取声明的第一个平台）。 */
    default Platform platform() {
        return publisher().profile().platforms().getFirst().platform();
    }

    default PublishRequest sampleRequest(String key) {
        return new PublishRequest(
                key,
                platform(),
                accountRef(),
                "Bladeless neck fan, now $24.99 #summer",
                List.of(MediaItem.image("https://static.example.com/assets/neck-fan.png", AspectRatio.SQUARE_1_1)),
                "https://www.example.com/p/neck-fan-1?utm_source=tck",
                "Neck fan",
                null,
                false);
    }

    private String newKey() {
        return String.valueOf(KEYS.incrementAndGet());
    }

    private CallContext ctx() {
        return publishContext(CountingBudget.allowing());
    }

    private SpiException failing(Scenario s) {
        assumeTrue(simulate(s), "scenario " + s + " not supported");
        SpiException e =
                catchThrowableOfType(SpiException.class, () -> publisher().publish(ctx(), sampleRequest(newKey())));
        assertThat(e).as("publish under " + s + " must throw SpiException").isNotNull();
        assertThat(String.valueOf(e.getMessage()))
                .as("exception message must not contain credentials")
                .doesNotContain(secret());
        return e;
    }

    // ---------------------------------------------------------------- 用例

    @Test
    default void profileIsConsistentWithPorts() {
        assertThat(PublishProfileValidator.violations(publisher()))
                .as("publish profile")
                .isEmpty();
    }

    @Test
    default void samePublishKeyReturnsTheSamePost() {
        assumeTrue(simulate(Scenario.OK));
        long before = createdPosts();
        String key = newKey();
        PublishOutcome first = publisher().publish(ctx(), sampleRequest(key));
        PublishOutcome again = publisher().publish(ctx(), sampleRequest(key));
        assertThat(refOf(again)).as("same idempotency key → same post").isEqualTo(refOf(first));
        assertThat(createdPosts() - before).as("posts created for one key").isEqualTo(1);
        PublishOutcome other = publisher().publish(ctx(), sampleRequest(newKey()));
        assertThat(refOf(other)).as("another key → another post").isNotEqualTo(refOf(first));
    }

    @Test
    default void publishedPostCanBeFoundByStatus() {
        assumeTrue(simulate(Scenario.OK));
        ExternalPostRef ref = refOf(publisher().publish(ctx(), sampleRequest(newKey())));
        PublishStatus s = publisher().status(ctx(), ref);
        assertThat(s.state()).isIn(PublishStatus.State.PUBLISHED, PublishStatus.State.PENDING);
    }

    @Test
    default void contentRejectionIsAnOutcomeNotAnException() {
        assumeTrue(simulate(Scenario.CONTENT_REJECTED));
        PublishOutcome o = publisher().publish(ctx(), sampleRequest(newKey()));
        assertThat(o).isInstanceOf(PublishOutcome.Rejected.class);
        PublishOutcome.Rejected r = (PublishOutcome.Rejected) o;
        assertThat(r.reasonCode())
                .isIn(
                        PublishReasons.CONTENT_REJECTED,
                        PublishReasons.MEDIA_INVALID,
                        PublishReasons.DUPLICATE_CONTENT,
                        PublishReasons.FORMAT_INVALID,
                        PublishReasons.OTHER);
        assertThat(r.message()).doesNotContain(secret());
    }

    @Test
    default void rateLimitedCarriesRetryAfter() {
        SpiException e = failing(Scenario.RATE_LIMITED);
        assertThat(e.kind()).isEqualTo(SpiException.Kind.RATE_LIMITED);
        assertThat(e.retryAfter()).isPresent();
    }

    @Test
    default void serverErrorIsRetryable() {
        assertThat(failing(Scenario.SERVER_ERROR).kind()).isEqualTo(SpiException.Kind.RETRYABLE);
    }

    @Test
    default void unauthorizedIsAuthFailed() {
        assertThat(failing(Scenario.AUTH_FAILED).kind()).isEqualTo(SpiException.Kind.AUTH_FAILED);
    }

    @Test
    default void unlinkedAccountIsRejectedWithReasonSoThePlatformCanFailOver() {
        SpiException e = failing(Scenario.NOT_LINKED);
        assertThat(e.kind()).isEqualTo(SpiException.Kind.BUSINESS_REJECTED);
        assertThat(e.reasonCode()).contains(PublishReasons.ACCOUNT_NOT_LINKED);
    }

    @Test
    default void readTimeoutOnPublishIsUnknownOutcome() {
        assertThat(failing(Scenario.READ_TIMEOUT).kind()).isEqualTo(SpiException.Kind.UNKNOWN_OUTCOME);
    }

    @Test
    default void exhaustedBudgetSendsNothing() {
        assumeTrue(simulate(Scenario.OK));
        long before = externalRequests();
        SpiException e = catchThrowableOfType(
                SpiException.class,
                () -> publisher().publish(publishContext(CountingBudget.refusing()), sampleRequest(newKey())));
        assertThat(e).isNotNull();
        assertThat(e.kind()).isEqualTo(SpiException.Kind.QUOTA_EXHAUSTED);
        assertThat(externalRequests()).as("no request when budget is refused").isEqualTo(before);
    }

    @Test
    default void declaredMetricsPortReturnsNonNegativeNumbers() {
        if (publisher().metrics().isEmpty()) {
            // 没提供端口就不能声明该能力（声明自洽另由 profileIsConsistentWithPorts 校验）；不算跳过
            assertThat(publisher().profile().has(PublishCapability.METRICS)).isFalse();
            return;
        }
        assumeTrue(simulate(Scenario.OK));
        ExternalPostRef ref = refOf(publisher().publish(ctx(), sampleRequest(newKey())));
        Optional<PostMetrics> m = publisher().metrics().orElseThrow().metrics(ctx(), ref);
        assertThat(m).isPresent();
    }

    @Test
    default void declaredDeletePortRemovesThePost() {
        if (publisher().delete().isEmpty()) {
            // 没提供端口就不能声明该能力（声明自洽另由 profileIsConsistentWithPorts 校验）；不算跳过
            assertThat(publisher().profile().has(PublishCapability.DELETE)).isFalse();
            return;
        }
        assumeTrue(simulate(Scenario.OK));
        ExternalPostRef ref = refOf(publisher().publish(ctx(), sampleRequest(newKey())));
        publisher().delete().orElseThrow().delete(ctx(), ref);
        publisher().delete().orElseThrow().delete(ctx(), ref);
        assertThat(publisher().status(ctx(), ref).state())
                .isIn(PublishStatus.State.DELETED, PublishStatus.State.NOT_FOUND);
    }

    @Test
    default void declaredAccountLinkGivesALinkAndListsCoveredPlatforms() {
        if (publisher().accountLink().isEmpty()) {
            // 没提供端口就不能声明该能力（声明自洽另由 profileIsConsistentWithPorts 校验）；不算跳过
            assertThat(publisher().profile().has(PublishCapability.ACCOUNT_LINK))
                    .isFalse();
            return;
        }
        assumeTrue(simulate(Scenario.OK));
        AccountLinkPort port = publisher().accountLink().orElseThrow();
        AccountLinkPort.ConnectLink link = port.connectLink(
                ctx(),
                new AccountLinkPort.ConnectRequest(platform(), "https://admin.example.com/growth/accounts", "st"));
        assertThat(link.url()).startsWith("http").doesNotContain(secret());
        List<AccountLinkPort.LinkedAccount> accounts = port.linkedAccounts(ctx());
        Set<Platform> covered = publisher().profile().platforms().stream()
                .map(p -> p.platform())
                .collect(java.util.stream.Collectors.toSet());
        assertThat(accounts).allSatisfy(a -> assertThat(covered).contains(a.platform()));
    }

    @Test
    default void healthDoesNotCallTheService() {
        long before = externalRequests();
        publisher().health(ctx());
        assertThat(externalRequests()).isEqualTo(before);
    }

    private static ExternalPostRef refOf(PublishOutcome o) {
        return switch (o) {
            case PublishOutcome.Published p -> p.ref();
            case PublishOutcome.Pending p -> p.ref();
            case PublishOutcome.Rejected r -> throw new AssertionError("unexpected rejection " + r.reasonCode());
        };
    }
}
