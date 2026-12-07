package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.agent.api.AssetApi;
import com.yuanyuan.agent.api.AssetApi.RegisterAssetCommand;
import com.yuanyuan.agent.api.InboxApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.todo.TodoCountApi;
import com.yuanyuan.common.todo.TodoScope;
import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.events.growth.PostPublishFailed;
import com.yuanyuan.growth.api.AccountLinkApi;
import com.yuanyuan.growth.api.AccountLinkApi.AccountLinkView;
import com.yuanyuan.growth.api.GrowthAccountApi;
import com.yuanyuan.growth.api.GrowthError;
import com.yuanyuan.growth.api.Platform;
import com.yuanyuan.growth.api.PostAdminApi;
import com.yuanyuan.growth.api.PostAdminApi.EditVariantCommand;
import com.yuanyuan.growth.api.PostAdminApi.PostView;
import com.yuanyuan.growth.api.PostAdminApi.ReviewCommand;
import com.yuanyuan.growth.api.PostAdminApi.SubmitCommand;
import com.yuanyuan.growth.api.PostAdminApi.VariantView;
import com.yuanyuan.growth.api.PostDraftApi;
import com.yuanyuan.growth.api.PostDraftApi.CreatePostDraftCommand;
import com.yuanyuan.growth.api.PostDraftApi.VariantTarget;
import com.yuanyuan.growth.api.PostStatus;
import com.yuanyuan.growth.api.PublishAdminApi;
import com.yuanyuan.growth.application.MetricsPuller;
import com.yuanyuan.growth.application.PublishExecutor;
import com.yuanyuan.growth.application.PublishExecutor.Result;
import com.yuanyuan.growth.application.PublishProviders;
import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.inventory.api.StockQueryApi.OfferStockView;
import com.yuanyuan.inventory.api.StockQueryApi.WarehouseStockView;
import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.product.api.PriceQueryApi;
import com.yuanyuan.product.api.PriceQueryApi.EffectivePriceView;
import com.yuanyuan.product.api.ProductBuyerApi;
import com.yuanyuan.product.api.ProductBuyerApi.ProductCardView;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.spi.runtime.SpiInvoker;
import com.yuanyuan.spi.runtime.plugin.PackageStatus;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 社媒发布执行（平台 SPI 计划 G3，设计变更 platform-spi #740 起）：两个发布接入包从正式产物 zip（target/payment-plugins）加载，Ayrshare（主用）
 * 指向 ayrshare-mock 容器、Zernio（备用）指向 zernio-mock 容器；商品、价格、库存用替身，素材是已在公开前缀 assets/ 的自有图。
 *
 * <ul>
 *   <li>{@code reviewedPostPublishedAtDueTimeAndWrittenBack}：审核通过的帖子未到期不发，到期由执行器经主用发出，变体回写外部 id 与链接，帖子 PUBLISHED；
 *   <li>{@code samePostPublishedOnce}（主计划验收）：两个线程同时处理同一任务只有一个抢到；首轮读超时后重试只在同一家、先查后发，mock 里该变体只有 1 条；
 *   <li>{@code primaryFailureSwitchesToBackup}：主用 401、主用没连接该平台 → 备用发出，主用 0 条；没连接的授权置 NEEDS_REAUTH；
 *   <li>{@code serverErrorRetriesOnSameProviderWithBackoff}：主用 5xx 两次 → 退避 1 分钟、2 分钟后仍由主用发出，备用 0 条；
 *   <li>{@code dailyCapStopsPublishing}（主计划验收）：账号上限 2、当天 3 个到期任务 → 发出 2 条，第 3 条顺延到下一业务日同一时刻；
 *   <li>{@code publishFailureGoesToInbox}（AGW，G3 #749 遗留）：发布失败 → 收件箱一条 post.variant.retry 建议（L0，只能忽略）；策略升 L1 后批准 = 该变体重新进队列；
 *   <li>{@code rejectedContentNotRetriedAndNotified}（主计划验收）：内容被拒 → FAILED、attempt = 1、不换备用、PostPublishFailed 一次、工作台待办计数；
 *   <li>{@code manualTaskIsOnlyReminded}：新账号预热期的 MANUAL 任务到点只置待人工发，两个 mock 都收不到发帖；人工登记后 PUBLISHED；
 *   <li>{@code checksRerunBeforePublish}：审核通过后库存跌破下限 → 发布前重跑检查不过，FAILED、不调接口；
 *   <li>{@code metricsPulled}：发出后跑指标拉取 → grw_post_metrics 一行（Pinterest 曝光 1200）；
 *   <li>{@code accountLinkViaConnectLink}：Zernio 连接链接 → 授权页带回签名 state 与账号 → LINKED；state 不对 GRW_LINK_STATE_INVALID；Ayrshare 给后台页面。
 * </ul>
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "shop.buyer.base-url=https://www.example.test",
            "shop.admin.base-url=https://admin.example.test"
        })
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@RecordApplicationEvents
class GrowthPublishIntegrationTest {

    static final GenericContainer<?> AYR = SharedContainers.ayrshareMock();
    static final GenericContainer<?> ZER = SharedContainers.zernioMock();
    static final long PRODUCT = 511L;
    static final long OFFER = 611L;
    static final long OPS = 2L;
    static final long REVIEWER = 3L;
    static final AtomicInteger HANDLES = new AtomicInteger();

    static volatile BigDecimal stock = new BigDecimal("100");

    @DynamicPropertySource
    static void external(DynamicPropertyRegistry r) {
        AYR.start();
        ZER.start();
        r.add("AYRSHARE_BASE_URL", () -> base(AYR, 12118) + "/api");
        r.add("AYRSHARE_CONNECT_URL", () -> base(AYR, 12118) + "/connect");
        r.add("AYRSHARE_API_KEY_REF", () -> "env:G3_TEST_AYRSHARE_KEY");
        r.add("G3_TEST_AYRSHARE_KEY", () -> "g3-test-ayrshare-key");
        r.add("AYRSHARE_TIMEOUT_MS", () -> "2000");
        r.add("ZERNIO_BASE_URL", () -> base(ZER, 12119) + "/api/v1");
        r.add("ZERNIO_API_KEY_REF", () -> "env:G3_TEST_ZERNIO_KEY");
        r.add("G3_TEST_ZERNIO_KEY", () -> "g3-test-zernio-key");
        r.add("ZERNIO_TIMEOUT_MS", () -> "2000");
        r.add("ZERNIO_PROFILE_ID", () -> "prof_g3");
    }

    static String base(GenericContainer<?> c, int port) {
        return "http://" + c.getHost() + ":" + c.getMappedPort(port);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Infra {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return SharedMySql.database();
        }

        @Bean
        DataRedisConnectionDetails redis() {
            return SharedContainers.redis();
        }

        @Bean
        @Primary
        ProductBuyerApi fakeProducts() {
            ProductBuyerApi m = mock(ProductBuyerApi.class);
            when(m.batchGetCards(anyList())).thenAnswer(inv -> {
                List<Long> ids = inv.getArgument(0);
                return ids.contains(PRODUCT)
                        ? List.of(new ProductCardView(
                                PRODUCT,
                                78L,
                                "Bladeless Neck Fan",
                                null,
                                null,
                                "/p/neck-fan-78?v=" + PRODUCT,
                                ProductStatus.ACTIVE,
                                true,
                                OFFER,
                                false))
                        : List.of();
            });
            return m;
        }

        @Bean
        @Primary
        OfferInternalApi fakeOffers() {
            OfferInternalApi m = mock(OfferInternalApi.class);
            OfferSnapshotView o = mock(OfferSnapshotView.class);
            when(o.offerId()).thenReturn(OFFER);
            when(o.productId()).thenReturn(PRODUCT);
            when(o.giftOnly()).thenReturn(false);
            when(m.listOnShelfOffersByProduct(anyLong()))
                    .thenAnswer(inv -> (long) inv.getArgument(0) == PRODUCT ? List.of(o) : List.of());
            return m;
        }

        @Bean
        @Primary
        PriceQueryApi fakePrices() {
            PriceQueryApi m = mock(PriceQueryApi.class);
            when(m.getEffectivePrices(any()))
                    .thenReturn(List.of(new EffectivePriceView(
                            OFFER,
                            PRODUCT,
                            Money.usd("24.99"),
                            Money.usd("29.99"),
                            "SALE",
                            1L,
                            Money.usd("29.99"),
                            "WAS_PRICE",
                            null,
                            null)));
            return m;
        }

        @Bean
        @Primary
        StockQueryApi fakeStock() {
            StockQueryApi m = mock(StockQueryApi.class);
            when(m.batchGetStock(anyList()))
                    .thenAnswer(inv -> List.of(new OfferStockView(
                            OFFER,
                            PRODUCT,
                            stock,
                            BigDecimal.ZERO,
                            stock.signum() > 0,
                            List.of(new WarehouseStockView(
                                    1L,
                                    "W1",
                                    stock.add(BigDecimal.ONE),
                                    BigDecimal.ZERO,
                                    BigDecimal.ZERO,
                                    BigDecimal.ZERO,
                                    BigDecimal.ONE)))));
            return m;
        }
    }

    @Autowired
    PostDraftApi drafts;

    @Autowired
    PostAdminApi posts;

    @Autowired
    GrowthAccountApi accounts;

    @Autowired
    AccountLinkApi links;

    @Autowired
    PublishAdminApi publishAdmin;

    @Autowired
    PublishExecutor executor;

    @Autowired
    PublishProviders providers;

    @Autowired
    MetricsPuller metrics;

    @Autowired
    AssetApi assets;

    @Autowired
    InboxApi inbox;

    @Autowired
    SpiInvoker spi;

    @Autowired
    List<TodoCountApi> todos;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    DbFeatureFlags flags;

    @Autowired
    ApplicationEvents events;

    @org.springframework.test.context.bean.override.mockito.MockitoBean
    com.yuanyuan.common.storage.ObjectStorage storage;

    final JsonMapper json = JsonMapper.builder().build();
    final HttpClient http = HttpClient.newHttpClient();
    long image;

    @BeforeAll
    void setUp() {
        flag(
                true,
                "growth.enabled",
                "growth.publish",
                "growth.publish.pinterest",
                "growth.publish.facebook",
                "agent.assets");
        flag(false, "growth.ai-creative");
        String sha = HexFormat.of()
                .formatHex(UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8))
                .substring(0, 64);
        image = assets.register(new RegisterAssetCommand(
                        "IMAGE",
                        null,
                        "assets/" + sha + ".png",
                        sha,
                        1000,
                        1500,
                        AssetApi.SOURCE_OWN,
                        null,
                        null,
                        "template render",
                        null,
                        PRODUCT,
                        OPS))
                .assetId();
    }

    @BeforeEach
    void reset() {
        stock = new BigDecimal("100");
        mockPost(AYR, 12118, "/_mock/reset", "{}");
        mockPost(ZER, 12119, "/_mock/reset", "{}");
        when(storage.publicUrl(anyString())).thenAnswer(inv -> "https://static.example.test/" + inv.getArgument(0));
        flag(true, "growth.publish", "growth.publish.pinterest", "growth.publish.facebook", "agent.gateway");
        providers.refresh();
    }

    // ---------------------------------------------------------------- 测试

    @Test
    void bothPackagesLoadFromZip() {
        assertThat(spi.packages())
                .filteredOn(p -> p.code().equals("publish-ayrshare") || p.code().equals("publish-zernio"))
                .extracting(PackageStatus::state)
                .containsExactly(PackageStatus.State.ACTIVE, PackageStatus.State.ACTIVE);
        assertThat(providers.boundCodes()).containsExactly("ayrshare", "zernio");
    }

    @Test
    void reviewedPostPublishedAtDueTimeAndWrittenBack() {
        long pin = account(Platform.PINTEREST, 3, false);
        long fb = account(Platform.FACEBOOK, 3, false);
        PostView p = approved(Map.of(Platform.PINTEREST, pin, Platform.FACEBOOK, fb));
        List<Long> tasks = taskIds(p.postId());
        assertThat(tasks).hasSize(2);
        // 还没到期：不发
        jdbc.sql("UPDATE grw_publish_task SET due_at = ? WHERE post_id = ?")
                .params(LocalDateTime.now(ZoneOffset.UTC).plusHours(3), p.postId())
                .update();
        assertThat(executor.process(tasks.getFirst())).isEqualTo(Result.SKIPPED);
        due(p.postId());
        for (Long t : tasks) {
            assertThat(executor.process(t)).isEqualTo(Result.PUBLISHED);
        }
        List<JsonNode> sent = mockPosts(AYR, 12118);
        assertThat(sent).hasSize(2);
        JsonNode pinPost = sent.stream()
                .filter(n -> n.path("platform").asString("").equals("pinterest"))
                .findFirst()
                .orElseThrow();
        assertThat(pinPost.path("link").asString("")).contains("utm_source=pinterest");
        assertThat(pinPost.path("mediaUrls").get(0).asString("")).startsWith("https://static.example.test/assets/");
        assertThat(mockPosts(ZER, 12119)).isEmpty();
        PostView after = posts.get(p.postId());
        assertThat(after.status()).isEqualTo(PostStatus.PUBLISHED);
        for (VariantView v : after.variants()) {
            assertThat(v.publishStatus()).isEqualTo("PUBLISHED");
            assertThat(v.providerCode()).isEqualTo("ayrshare");
            assertThat(v.externalUrl()).startsWith("https://");
            assertThat(v.externalPostId()).isNotBlank();
            assertThat(v.publishedAt()).isNotNull();
            assertThat(v.taskStatus()).isEqualTo("DONE");
        }
    }

    @Test
    void samePostPublishedOnce() throws Exception {
        long pin = account(Platform.PINTEREST, 5, false);
        PostView p = approved(Map.of(Platform.PINTEREST, pin));
        long task = taskIds(p.postId()).getFirst();
        due(p.postId());
        CountDownLatch go = new CountDownLatch(1);
        CompletableFuture<Result> a = CompletableFuture.supplyAsync(() -> await(go, task));
        CompletableFuture<Result> b = CompletableFuture.supplyAsync(() -> await(go, task));
        go.countDown();
        List<Result> rs = List.of(a.get(), b.get());
        assertThat(rs).containsExactlyInAnyOrder(Result.PUBLISHED, Result.SKIPPED);
        long variant = p.variants().getFirst().variantId();
        assertThat(postsFor(AYR, 12118, "pv:" + variant)).isEqualTo(1);

        // 首轮读超时（已受理但没收到应答）：钉住同一家重试，先查后发，不重复
        PostView q = approved(Map.of(Platform.PINTEREST, account(Platform.PINTEREST, 5, false)));
        long task2 = taskIds(q.postId()).getFirst();
        long variant2 = q.variants().getFirst().variantId();
        due(q.postId());
        mockPost(AYR, 12118, "/_mock/faults", "{\"kind\":\"timeout\",\"ms\":4000}");
        assertThat(executor.process(task2)).isEqualTo(Result.RETRY);
        Map<String, Object> row = taskRow(task2);
        assertThat(row.get("provider_code")).isEqualTo("ayrshare");
        assertThat(((Number) row.get("attempt")).intValue()).isEqualTo(1);
        Thread.sleep(2500); // 等模拟服务把那条延迟应答发完
        retryNow(task2);
        assertThat(executor.process(task2)).isEqualTo(Result.PUBLISHED);
        assertThat(postsFor(AYR, 12118, "pv:" + variant2)).isEqualTo(1);
        assertThat(mockPosts(ZER, 12119)).isEmpty();
    }

    @Test
    void primaryFailureSwitchesToBackup() {
        long pin = account(Platform.PINTEREST, 5, false);
        PostView p = approved(Map.of(Platform.PINTEREST, pin));
        long task = taskIds(p.postId()).getFirst();
        long variant = p.variants().getFirst().variantId();
        due(p.postId());
        mockPost(AYR, 12118, "/_mock/faults", "{\"kind\":\"auth\"}");
        assertThat(executor.process(task)).isEqualTo(Result.PUBLISHED);
        assertThat(postsFor(AYR, 12118, "pv:" + variant)).isZero();
        assertThat(mockPosts(ZER, 12119))
                .singleElement()
                .satisfies(n -> assertThat(n.path("key").asString("")).isEqualTo(String.valueOf(variant)));
        assertThat(posts.get(p.postId()).variants().getFirst().providerCode()).isEqualTo("zernio");

        // 主用上没连接该平台（Ayrshare code 156）→ 备用；主用的授权置 NEEDS_REAUTH
        long pin2 = account(Platform.PINTEREST, 5, false);
        PostView q = approved(Map.of(Platform.PINTEREST, pin2));
        long task2 = taskIds(q.postId()).getFirst();
        due(q.postId());
        mockPost(AYR, 12118, "/_mock/accounts", "{\"platforms\":[\"instagram\"]}");
        assertThat(executor.process(task2)).isEqualTo(Result.PUBLISHED);
        assertThat(taskRow(task2).get("provider_code")).isEqualTo("zernio");
        assertThat(links.links(pin2))
                .filteredOn(l -> l.providerCode().equals("ayrshare"))
                .extracting(AccountLinkView::status)
                .containsExactly("NEEDS_REAUTH");
    }

    /** 已钉住的任务（上一次结果未定）遇到“未发出”类错误：保持钉住重试，不换家、不直接判失败（全局 review H4）。 */
    @Test
    void pinnedTaskStaysPinnedWhenProviderRejectsAuth() {
        long pin = account(Platform.PINTEREST, 5, false);
        PostView p = approved(Map.of(Platform.PINTEREST, pin));
        long task = taskIds(p.postId()).getFirst();
        due(p.postId());
        jdbc.sql("UPDATE grw_publish_task SET provider_code = 'ayrshare' WHERE id = ?")
                .param(task)
                .update();
        mockPost(AYR, 12118, "/_mock/faults", "{\"kind\":\"auth\"}");
        assertThat(executor.process(task)).isEqualTo(Result.RETRY);
        assertThat(taskRow(task).get("provider_code")).isEqualTo("ayrshare");
        assertThat(mockPosts(ZER, 12119)).isEmpty();
        retryNow(task);
        assertThat(executor.process(task)).isEqualTo(Result.PUBLISHED);
        assertThat(taskRow(task).get("provider_code")).isEqualTo("ayrshare");
        assertThat(mockPosts(ZER, 12119)).isEmpty();
    }

    @Test
    void serverErrorRetriesOnSameProviderWithBackoff() {
        long pin = account(Platform.PINTEREST, 5, false);
        PostView p = approved(Map.of(Platform.PINTEREST, pin));
        long task = taskIds(p.postId()).getFirst();
        due(p.postId());
        mockPost(AYR, 12118, "/_mock/faults", "{\"kind\":\"server\",\"count\":2}");
        Instant t0 = Instant.now();
        assertThat(executor.process(task)).isEqualTo(Result.RETRY);
        assertThat(nextAttempt(task)).isBetween(t0.plusSeconds(50), t0.plusSeconds(70));
        assertThat(taskRow(task).get("provider_code")).isEqualTo("ayrshare");
        retryNow(task);
        Instant t1 = Instant.now();
        assertThat(executor.process(task)).isEqualTo(Result.RETRY);
        assertThat(nextAttempt(task)).isBetween(t1.plusSeconds(110), t1.plusSeconds(130));
        retryNow(task);
        assertThat(executor.process(task)).isEqualTo(Result.PUBLISHED);
        assertThat(taskRow(task).get("provider_code")).isEqualTo("ayrshare");
        assertThat(((Number) taskRow(task).get("attempt")).intValue()).isEqualTo(2);
        assertThat(mockPosts(ZER, 12119)).isEmpty();
    }

    @Test
    void dailyCapStopsPublishing() {
        long fb = account(Platform.FACEBOOK, 2, false);
        List<Long> tasks = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            PostView p = approved(Map.of(Platform.FACEBOOK, fb));
            due(p.postId());
            tasks.add(taskIds(p.postId()).getFirst());
        }
        List<Result> rs = tasks.stream().map(executor::process).toList();
        assertThat(rs).containsExactly(Result.PUBLISHED, Result.PUBLISHED, Result.DEFERRED);
        assertThat(mockPosts(AYR, 12118)).hasSize(2);
        Map<String, Object> third = taskRow(tasks.get(2));
        assertThat(third.get("status")).isEqualTo("PENDING");
        assertThat(third.get("last_error")).isEqualTo("DAILY_CAP");
        LocalDateTime dueAt = (LocalDateTime) third.get("due_at");
        var la = java.time.ZoneId.of("America/Los_Angeles");
        assertThat(dueAt.toInstant(ZoneOffset.UTC).atZone(la).toLocalDate())
                .isEqualTo(Instant.now().atZone(la).toLocalDate().plusDays(1));
        // 顺延后今天再跑也不发
        assertThat(executor.process(tasks.get(2))).isEqualTo(Result.SKIPPED);
    }

    @Test
    void rejectedContentNotRetriedAndNotified() {
        long pin = account(Platform.PINTEREST, 5, false);
        PostView p = approved(Map.of(Platform.PINTEREST, pin));
        long task = taskIds(p.postId()).getFirst();
        long variant = p.variants().getFirst().variantId();
        due(p.postId());
        mockPost(AYR, 12118, "/_mock/faults", "{\"kind\":\"content\"}");
        assertThat(executor.process(task)).isEqualTo(Result.FAILED);
        Map<String, Object> row = taskRow(task);
        assertThat(row.get("status")).isEqualTo("FAILED");
        assertThat(((Number) row.get("attempt")).intValue()).isEqualTo(1);
        assertThat(executor.process(task)).isEqualTo(Result.SKIPPED);
        assertThat(mockPosts(ZER, 12119)).isEmpty();
        VariantView v = posts.get(p.postId()).variants().getFirst();
        assertThat(v.publishStatus()).isEqualTo("FAILED");
        assertThat(v.publishError()).contains("CONTENT_REJECTED");
        assertThat(posts.get(p.postId()).status()).isEqualTo(PostStatus.FAILED);
        List<PostPublishFailed> failed = events.stream(PostPublishFailed.class)
                .filter(e -> e.variantId() == variant)
                .toList();
        assertThat(failed).singleElement().satisfies(e -> {
            assertThat(e.reasonCode()).isEqualTo("CONTENT_REJECTED");
            assertThat(e.platform()).isEqualTo("PINTEREST");
            assertThat(e.bizNo()).isEqualTo(String.valueOf(variant));
        });
        long todo = todos.stream()
                .filter(t -> t.types().contains("GROWTH_PUBLISH_FAILED"))
                .findFirst()
                .orElseThrow()
                .countTodo(TodoScope.OPS, null, List.of("GROWTH_PUBLISH_FAILED"))
                .get("GROWTH_PUBLISH_FAILED");
        assertThat(todo).isPositive();
    }

    @Test
    void publishFailureGoesToInbox() {
        long pin = account(Platform.PINTEREST, 5, false);
        PostView p = approved(Map.of(Platform.PINTEREST, pin));
        long task = taskIds(p.postId()).getFirst();
        long variant = p.variants().getFirst().variantId();
        due(p.postId());
        mockPost(AYR, 12118, "/_mock/faults", "{\"kind\":\"content\"}");
        assertThat(executor.process(task)).isEqualTo(Result.FAILED);
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(20))
                .until(() -> !inbox.pending("post.variant.retry", "variant:" + variant)
                        .isEmpty());
        InboxApi.InboxItemView notice =
                inbox.pending("post.variant.retry", "variant:" + variant).getFirst();
        assertThat(notice.type()).isEqualTo("SUGGESTION");
        assertThat(notice.source()).isEqualTo("ROLE:system");
        assertThatThrownBy(() -> inbox.approve(notice.id(), REVIEWER))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("AGT_INBOX_NOT_EXECUTABLE"));
        inbox.reject(notice.id(), com.yuanyuan.agent.api.RejectReason.NOT_NOW, null, REVIEWER);

        // 策略升到 L1：下一次失败的条目可批准，批准 = 该变体重新进发布队列
        jdbc.sql("UPDATE agt_action_policy SET level = 'L1' WHERE action_code = 'post.variant.retry'")
                .update();
        try {
            PostView q = approved(Map.of(Platform.PINTEREST, pin));
            long task2 = taskIds(q.postId()).getFirst();
            long variant2 = q.variants().getFirst().variantId();
            due(q.postId());
            mockPost(AYR, 12118, "/_mock/faults", "{\"kind\":\"content\"}");
            assertThat(executor.process(task2)).isEqualTo(Result.FAILED);
            org.awaitility.Awaitility.await()
                    .atMost(java.time.Duration.ofSeconds(20))
                    .until(() -> !inbox.pending("post.variant.retry", "variant:" + variant2)
                            .isEmpty());
            InboxApi.InboxItemView item =
                    inbox.pending("post.variant.retry", "variant:" + variant2).getFirst();
            assertThat(item.type()).isEqualTo("PREPARED");
            mockPost(AYR, 12118, "/_mock/reset", "{}");
            inbox.approve(item.id(), REVIEWER);
            assertThat(taskRow(task2).get("status")).isEqualTo("PENDING");
            assertThat(posts.get(q.postId()).status()).isEqualTo(PostStatus.SCHEDULED);
            assertThat(posts.get(q.postId()).variants().getFirst().publishStatus())
                    .isEqualTo("QUEUED");
        } finally {
            jdbc.sql("UPDATE agt_action_policy SET level = 'L0' WHERE action_code = 'post.variant.retry'")
                    .update();
        }
    }

    @Test
    void manualTaskIsOnlyReminded() {
        long pin = account(Platform.PINTEREST, 5, true);
        PostView p = approved(Map.of(Platform.PINTEREST, pin));
        long task = taskIds(p.postId()).getFirst();
        long variant = p.variants().getFirst().variantId();
        assertThat(taskRow(task).get("mode")).isEqualTo("MANUAL");
        due(p.postId());
        executor.runDue(50);
        assertThat(taskRow(task).get("status")).isEqualTo("MANUAL_DUE");
        assertThat(postsFor(AYR, 12118, "pv:" + variant)).isZero();
        assertThat(mockPosts(ZER, 12119)).isEmpty();
        assertThat(posts.get(p.postId()).variants().getFirst().publishStatus()).isEqualTo("MANUAL_DUE");
        assertThatThrownBy(() -> publishAdmin.markManualPublished(variant, "http://insecure.example/x", OPS))
                .isInstanceOf(BizException.class);
        publishAdmin.markManualPublished(variant, "https://www.pinterest.com/pin/12345/", OPS);
        assertThat(taskRow(task).get("status")).isEqualTo("MANUAL_DONE");
        VariantView v = posts.get(p.postId()).variants().getFirst();
        assertThat(v.publishStatus()).isEqualTo("PUBLISHED");
        assertThat(v.externalUrl()).isEqualTo("https://www.pinterest.com/pin/12345/");
        assertThatThrownBy(() -> publishAdmin.markManualPublished(variant, "https://www.pinterest.com/pin/1/", OPS))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(GrowthError.GRW_MANUAL_NOT_DUE.code());
    }

    @Test
    void checksRerunBeforePublish() {
        long pin = account(Platform.PINTEREST, 5, false);
        PostView p = approved(Map.of(Platform.PINTEREST, pin));
        long task = taskIds(p.postId()).getFirst();
        long variant = p.variants().getFirst().variantId();
        due(p.postId());
        stock = new BigDecimal("5");
        assertThat(executor.process(task)).isEqualTo(Result.FAILED);
        assertThat((String) taskRow(task).get("last_error")).startsWith("CHECK_FAILED:STOCK_TOO_LOW");
        assertThat(postsFor(AYR, 12118, "pv:" + variant)).isZero();
    }

    @Test
    void metricsPulled() {
        long pin = account(Platform.PINTEREST, 5, false);
        PostView p = approved(Map.of(Platform.PINTEREST, pin));
        long task = taskIds(p.postId()).getFirst();
        long variant = p.variants().getFirst().variantId();
        due(p.postId());
        assertThat(executor.process(task)).isEqualTo(Result.PUBLISHED);
        assertThat(metrics.run()).isPositive();
        Map<String, Object> m = jdbc.sql("SELECT * FROM grw_post_metrics WHERE variant_id = ?")
                .param(variant)
                .query()
                .singleRow();
        assertThat(((Number) m.get("impressions")).longValue()).isEqualTo(1200);
        assertThat(((Number) m.get("clicks_platform")).longValue()).isEqualTo(18);
        assertThat(m.get("provider_code")).isEqualTo("ayrshare");
    }

    @Test
    void accountLinkViaConnectLink() throws Exception {
        long pin = accounts.create(new GrowthAccountApi.SaveAccountCommand(
                        Platform.PINTEREST,
                        "g3_link_" + HANDLES.incrementAndGet(),
                        "vsmall",
                        5,
                        "ACTIVE",
                        Instant.now().minus(Duration.ofDays(1)),
                        OPS))
                .accountId();
        assertThat(links.links(pin)).extracting(AccountLinkView::status).containsExactly("NONE", "NONE");
        mockPost(ZER, 12119, "/_mock/accounts", "{\"accounts\":[]}");
        AccountLinkApi.ConnectLinkView link = links.connectLink(pin, "zernio", OPS);
        // 授权页（模拟）：带回 redirect_url 里的 state，并新建账号
        URI auth = URI.create(link.url());
        assertThat(auth.getPath()).isEqualTo("/oauth/pinterest");
        String redirect = query(auth.getRawQuery(), "redirect_url");
        assertThat(redirect).startsWith("https://admin.example.test/growth/accounts?link=" + pin);
        HttpResponse<Void> page = http.send(
                HttpRequest.newBuilder(URI.create(base(ZER, 12119) + auth.getRawPath() + "?" + auth.getRawQuery()))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.discarding());
        assertThat(page.statusCode()).isEqualTo(302);
        URI back = URI.create(page.headers().firstValue("location").orElseThrow());
        String state = query(back.getRawQuery(), "state");
        String accountId = query(back.getRawQuery(), "accountId");
        assertThatThrownBy(() -> links.completeLink(pin, "zernio", state + "x", accountId, OPS))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(GrowthError.GRW_LINK_STATE_INVALID.code());
        assertThatThrownBy(() -> links.completeLink(pin, "zernio", state, accountId, REVIEWER))
                .isInstanceOf(BizException.class);
        List<AccountLinkView> after = links.completeLink(pin, "zernio", state, accountId, OPS);
        assertThat(after)
                .filteredOn(l -> l.providerCode().equals("zernio"))
                .singleElement()
                .satisfies(l -> {
                    assertThat(l.status()).isEqualTo("LINKED");
                    assertThat(l.accountRef()).isEqualTo(accountId);
                });
        // Ayrshare Premium：后台页面，授权后同步
        AccountLinkApi.ConnectLinkView ayr = links.connectLink(pin, "ayrshare", OPS);
        assertThat(ayr.url()).startsWith(base(AYR, 12118) + "/connect?platform=pinterest");
        assertThat(links.syncLinks(pin, OPS))
                .filteredOn(l -> l.providerCode().equals("ayrshare"))
                .extracting(AccountLinkView::status)
                .containsExactly("LINKED");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = DATABASE()"
                                + " AND table_name = 'grw_account_link' AND column_name LIKE '%token%'")
                        .query(Long.class)
                        .single())
                .as("令牌不落库")
                .isZero();
    }

    // ---------------------------------------------------------------- 工具

    Result await(CountDownLatch go, long task) {
        try {
            go.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return executor.process(task);
    }

    void flag(boolean on, String... keys) {
        for (String k : keys) {
            jdbc.sql("UPDATE feature_flag SET enabled = ? WHERE flag_key = ?")
                    .params(on ? 1 : 0, k)
                    .update();
        }
        flags.invalidate();
    }

    /** 新账号（每个测试自己的，互不影响每日上限），已在两家同步授权。 */
    long account(Platform platform, int dailyCap, boolean warmingUp) {
        long id = accounts.create(new GrowthAccountApi.SaveAccountCommand(
                        platform,
                        "g3_" + platform.utmSource() + "_" + HANDLES.incrementAndGet(),
                        "vsmall",
                        dailyCap,
                        "ACTIVE",
                        warmingUp
                                ? Instant.now().plus(Duration.ofDays(20))
                                : Instant.now().minus(Duration.ofDays(1)),
                        OPS))
                .accountId();
        assertThat(links.syncLinks(id, OPS)).extracting(AccountLinkView::status).containsExactly("LINKED", "LINKED");
        return id;
    }

    /** 建帖（不用 AI）、填文案与图、提交、审核通过。 */
    PostView approved(Map<Platform, Long> targets) {
        List<VariantTarget> ts = targets.entrySet().stream()
                .map(e -> new VariantTarget(e.getKey(), e.getValue()))
                .toList();
        PostView p = drafts.createDraft(new CreatePostDraftCommand(
                "g3-" + UUID.randomUUID(),
                "Stay cool this summer",
                null,
                null,
                null,
                List.of(PRODUCT),
                ts,
                false,
                PostDraftApi.SOURCE_MANUAL,
                OPS));
        for (VariantView v : p.variants()) {
            p = posts.editVariant(new EditVariantCommand(
                    p.postId(),
                    v.variantId(),
                    p.version(),
                    v.accountId(),
                    "Bladeless neck fan for hot commutes.",
                    List.of("summer"),
                    v.platform() == Platform.PINTEREST ? List.of(image) : List.of(),
                    null,
                    null,
                    OPS));
        }
        p = posts.submitForReview(new SubmitCommand(p.postId(), p.version(), null, OPS));
        return posts.approve(new ReviewCommand(p.postId(), p.version(), "ok", REVIEWER));
    }

    List<Long> taskIds(long postId) {
        return jdbc.sql("SELECT id FROM grw_publish_task WHERE post_id = ? ORDER BY id")
                .param(postId)
                .query(Long.class)
                .list();
    }

    void due(long postId) {
        jdbc.sql("UPDATE grw_publish_task SET due_at = ? WHERE post_id = ?")
                .params(LocalDateTime.now(ZoneOffset.UTC).minusSeconds(5), postId)
                .update();
    }

    void retryNow(long task) {
        jdbc.sql("UPDATE grw_publish_task SET next_attempt_at = ? WHERE id = ?")
                .params(LocalDateTime.now(ZoneOffset.UTC).minusSeconds(1), task)
                .update();
    }

    Instant nextAttempt(long task) {
        return ((LocalDateTime) taskRow(task).get("next_attempt_at")).toInstant(ZoneOffset.UTC);
    }

    Map<String, Object> taskRow(long task) {
        return jdbc.sql("SELECT * FROM grw_publish_task WHERE id = ?")
                .param(task)
                .query()
                .singleRow();
    }

    List<JsonNode> mockPosts(GenericContainer<?> c, int port) {
        List<JsonNode> out = new ArrayList<>();
        json.readTree(mockGet(c, port, "/_mock/posts")).path("posts").forEach(out::add);
        return out;
    }

    long postsFor(GenericContainer<?> c, int port, String notes) {
        long n = 0;
        for (JsonNode x : json.readTree(mockGet(c, port, "/_mock/posts")).path("posts")) {
            if (x.path("notes").asString("").equals(notes)) {
                n++;
            }
        }
        return n;
    }

    String mockGet(GenericContainer<?> c, int port, String path) {
        try {
            return http.send(
                            HttpRequest.newBuilder(URI.create(base(c, port) + path))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString())
                    .body();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    void mockPost(GenericContainer<?> c, int port, String path, String body) {
        try {
            http.send(
                    HttpRequest.newBuilder(URI.create(base(c, port) + path))
                            .header("content-type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(body))
                            .build(),
                    HttpResponse.BodyHandlers.discarding());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static String query(String raw, String name) {
        for (String kv : raw.split("&")) {
            String[] p = kv.split("=", 2);
            if (p[0].equals(name)) {
                return URLDecoder.decode(p.length > 1 ? p[1] : "", StandardCharsets.UTF_8);
            }
        }
        return null;
    }
}
