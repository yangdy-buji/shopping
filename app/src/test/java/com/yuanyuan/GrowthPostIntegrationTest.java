package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.agent.api.AssetApi;
import com.yuanyuan.agent.api.AssetApi.AssetView;
import com.yuanyuan.agent.api.AssetApi.RegisterAssetCommand;
import com.yuanyuan.agent.api.AssetApi.SetLicenseCommand;
import com.yuanyuan.agent.api.LicenseScope;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.growth.api.GrowthAccountApi;
import com.yuanyuan.growth.api.Platform;
import com.yuanyuan.growth.api.PostAdminApi;
import com.yuanyuan.growth.api.PostAdminApi.CheckIssue;
import com.yuanyuan.growth.api.PostAdminApi.EditVariantCommand;
import com.yuanyuan.growth.api.PostAdminApi.PostView;
import com.yuanyuan.growth.api.PostAdminApi.ReviewCommand;
import com.yuanyuan.growth.api.PostAdminApi.ScheduleCommand;
import com.yuanyuan.growth.api.PostAdminApi.SubmitCommand;
import com.yuanyuan.growth.api.PostAdminApi.VariantView;
import com.yuanyuan.growth.api.PostDraftApi;
import com.yuanyuan.growth.api.PostDraftApi.CreatePostDraftCommand;
import com.yuanyuan.growth.api.PostDraftApi.VariantTarget;
import com.yuanyuan.growth.api.PostStatus;
import com.yuanyuan.growth.infrastructure.PublishQueueWriter;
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
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 引流帖子（平台 SPI 计划 G2，设计变更 platform-spi #710–#729），MySQL + Redis + 进程内 Claude 桩；商品、价格、库存用替身：
 *
 * <ul>
 *   <li>{@code createDraftIsIdempotent}：同一 requestId 两次只一篇；
 *   <li>{@code eachVariantHasOwnShortLink}（主计划验收）：三平台变体 → ana_short_link 三行，variant_id、utm_content 各不相同；Pinterest 帖子链接是商品页 + UTM；
 *   <li>{@code unreviewedPostCannotEnterQueue}（主计划验收）：DRAFT / IN_REVIEW 没有发布任务，直接排期 GRW_NOT_APPROVED，写入器对未审核帖子写不进；
 *       审核通过后才有任务（同商品各平台错开 ≥ 2 小时）；审核通过后再编辑撤出队列、回到草稿；
 *   <li>{@code redLineTextBlocked}（经 G1 ContentGuardApi）：FDA approved 标在变体上、提交被拒 GRW_CONTENT_VIOLATION（CERT_CLAIM）；
 *   <li>{@code priceMismatchBlocksSubmit}、{@code lowStockBlocksSubmit}；
 *   <li>{@code unlicensedAssetBlocksSubmit}（经 G1 AssetApi）：只许站内的素材保存即被拒；授权撤销后提交被拒，已排期的帖子置回草稿；
 *   <li>{@code aiUnavailableGivesBlankTemplate}：模型服务 500 → 空白变体由人写，短链照建。
 * </ul>
 */
@SpringBootTest(
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "shop.buyer.base-url=https://www.example.test"
        })
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class GrowthPostIntegrationTest {

    static final ClaudeApiStub STUB = new ClaudeApiStub();
    static final long PRODUCT = 501L;
    static final long OFFER = 601L;
    static final long OPS = 2L;
    static final long REVIEWER = 3L;

    /** 替身状态：可售库存、AI 文案里的价格与额外文字。 */
    static volatile BigDecimal stock = new BigDecimal("100");

    static volatile String aiExtra = "";

    @DynamicPropertySource
    static void external(DynamicPropertyRegistry r) {
        r.add("ANTHROPIC_BASE_URL", STUB::baseUrl);
        r.add("ANTHROPIC_API_KEY_REF", () -> "env:G2_TEST_ANTHROPIC_KEY");
        r.add("G2_TEST_ANTHROPIC_KEY", () -> "sk-ant-g2-test-not-a-real-key");
        r.add("ANTHROPIC_TIMEOUT_MS", () -> "5000");
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Infra {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return SharedMySql.database();
        }

        @Bean
        @ServiceConnection(name = "redis")
        GenericContainer<?> redis() {
            return new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);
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
                                77L,
                                "Stoneware Mug 12oz",
                                null,
                                null,
                                "/p/stoneware-mug-77?v=" + PRODUCT,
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

    /** AI 应答：三个平台各一条变体（Pinterest、Instagram 建议第一张图）。 */
    static String respond(String body) {
        if (!body.contains("social media copywriter")) {
            return null;
        }
        String text = "Cozy stoneware mug for slow mornings. Now $24.99." + aiExtra;
        return "{\"title\":\"Slow mornings\",\"body\":\"" + text
                + "\",\"sellingPoints\":[\"Stoneware\"],\"cta\":\"Shop now\","
                + "\"hashtags\":[\"mug\",\"coffee\"],\"variants\":["
                + "{\"platform\":\"PINTEREST\",\"text\":\"" + text
                + "\",\"hashtags\":[\"mug\",\"coffee\"],\"suggestedImageRefs\":[\"A1\"],\"overlayText\":\"Slow mornings\"},"
                + "{\"platform\":\"INSTAGRAM\",\"text\":\"" + text
                + " Link in bio.\",\"hashtags\":[\"mug\"],\"suggestedImageRefs\":[\"A1\"],\"overlayText\":\"\"},"
                + "{\"platform\":\"X\",\"text\":\"" + text
                + "\",\"hashtags\":[\"mug\"],\"suggestedImageRefs\":[],\"overlayText\":\"\"}]}";
    }

    @Autowired
    PostDraftApi drafts;

    @Autowired
    PostAdminApi posts;

    @Autowired
    GrowthAccountApi accounts;

    @Autowired
    AssetApi assets;

    @Autowired
    PublishQueueWriter queue;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    DbFeatureFlags flags;

    private final Map<Platform, Long> accountIds = new java.util.EnumMap<>(Platform.class);
    private long ownAsset;
    private long supplierAsset;

    @BeforeAll
    void setUp() {
        flags(true, "growth.enabled", "growth.ai-creative", "agent.ai", "agent.assets", "agent.content-guard");
        for (Platform p : List.of(Platform.PINTEREST, Platform.INSTAGRAM, Platform.X)) {
            accountIds.put(
                    p,
                    accounts.create(new GrowthAccountApi.SaveAccountCommand(
                                    p,
                                    "vsmall_" + p.utmSource(),
                                    "vsmall",
                                    3,
                                    "ACTIVE",
                                    Instant.now().minus(Duration.ofDays(1)),
                                    OPS))
                            .accountId());
        }
        ownAsset = assets.register(new RegisterAssetCommand(
                        "IMAGE",
                        "https://img.example.test/mug-own.jpg",
                        null,
                        null,
                        1080,
                        1080,
                        AssetApi.SOURCE_OWN,
                        null,
                        null,
                        "own photo",
                        null,
                        PRODUCT,
                        OPS))
                .assetId();
        supplierAsset = assets.register(new RegisterAssetCommand(
                        "IMAGE",
                        "https://img.supplier.example/mug.jpg",
                        null,
                        null,
                        null,
                        null,
                        AssetApi.SOURCE_SUPPLIER_PREFIX + "42",
                        "9001",
                        Set.of(LicenseScope.SITE),
                        null,
                        null,
                        null,
                        OPS))
                .assetId();
    }

    @AfterAll
    void stopStub() {
        STUB.close();
    }

    @BeforeEach
    void reset() {
        STUB.mode(ClaudeApiStub.Mode.OK);
        STUB.responder(GrowthPostIntegrationTest::respond);
        stock = new BigDecimal("100");
        aiExtra = "";
        // 其他测试排期的同商品任务不影响错峰断言
        jdbc.sql("UPDATE grw_publish_task SET status = 'CANCELLED' WHERE status = 'PENDING'")
                .update();
    }

    void flags(boolean on, String... keys) {
        for (String k : keys) {
            jdbc.sql("UPDATE feature_flag SET enabled = ? WHERE flag_key = ?")
                    .params(on ? 1 : 0, k)
                    .update();
        }
        flags.invalidate();
    }

    PostView draft(String requestId) {
        return drafts.createDraft(new CreatePostDraftCommand(
                requestId,
                "Cozy mugs for slow mornings",
                null,
                null,
                null,
                List.of(PRODUCT),
                List.of(
                        new VariantTarget(Platform.PINTEREST, accountIds.get(Platform.PINTEREST)),
                        new VariantTarget(Platform.INSTAGRAM, accountIds.get(Platform.INSTAGRAM)),
                        new VariantTarget(Platform.X, accountIds.get(Platform.X))),
                true,
                PostDraftApi.SOURCE_MANUAL,
                OPS));
    }

    static VariantView variant(PostView p, Platform platform) {
        return p.variants().stream()
                .filter(v -> v.platform() == platform)
                .findFirst()
                .orElseThrow();
    }

    PostView editText(PostView p, Platform platform, String text) {
        VariantView v = variant(p, platform);
        return posts.editVariant(new EditVariantCommand(
                p.postId(),
                v.variantId(),
                p.version(),
                v.accountId(),
                text,
                v.hashtags(),
                v.assets().stream().map(PostAdminApi.VariantAsset::assetId).toList(),
                v.overlayText(),
                null,
                OPS));
    }

    long pendingTasks(long postId) {
        return jdbc.sql("SELECT COUNT(*) FROM grw_publish_task WHERE post_id = ? AND status = 'PENDING'")
                .param(postId)
                .query(Long.class)
                .single();
    }

    long allTasks(long postId) {
        return jdbc.sql("SELECT COUNT(*) FROM grw_publish_task WHERE post_id = ?")
                .param(postId)
                .query(Long.class)
                .single();
    }

    @SuppressWarnings("unchecked")
    static List<CheckIssue> issues(BizException e) {
        return (List<CheckIssue>) e.details().get("issues");
    }

    // ---------------------------------------------------------------- 测试

    @Test
    void createDraftIsIdempotent() {
        String rid = "it-idem-" + UUID.randomUUID();
        PostView a = draft(rid);
        PostView b = draft(rid);
        assertThat(b.postId()).isEqualTo(a.postId());
        assertThat(jdbc.sql("SELECT COUNT(*) FROM grw_post WHERE request_id = ?")
                        .param(rid)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        assertThat(a.aiStatus()).isEqualTo("OK");
        assertThat(a.status()).isEqualTo(PostStatus.DRAFT);
    }

    @Test
    void eachVariantHasOwnShortLink() {
        PostView p = draft("it-links-" + UUID.randomUUID());
        assertThat(p.variants()).hasSize(3);
        List<Long> ids = p.variants().stream().map(VariantView::variantId).toList();
        List<Map<String, Object>> rows = jdbc.sql(
                        "SELECT id, variant_id, JSON_UNQUOTE(JSON_EXTRACT(utm, '$.utm_content')) AS content,"
                                + " JSON_UNQUOTE(JSON_EXTRACT(utm, '$.utm_source')) AS source FROM ana_short_link WHERE variant_id IN (:ids)")
                .param("ids", ids)
                .query()
                .listOfRows();
        assertThat(rows).hasSize(3);
        assertThat(rows.stream().map(r -> r.get("variant_id")).distinct()).hasSize(3);
        assertThat(rows.stream().map(r -> r.get("content")).distinct()).hasSize(3);
        for (VariantView v : p.variants()) {
            assertThat(v.shortLinkId()).isNotNull();
            assertThat(v.utmContent()).isEqualTo("pv_" + Long.toString(v.variantId(), 36));
            assertThat(rows).anySatisfy(r -> {
                assertThat(((Number) r.get("variant_id")).longValue()).isEqualTo(v.variantId());
                assertThat(r.get("content")).isEqualTo(v.utmContent());
                assertThat(r.get("source")).isEqualTo(v.platform().utmSource());
            });
        }
        assertThat(variant(p, Platform.PINTEREST).linkUrl())
                .startsWith("https://www.example.test/p/stoneware-mug-77?v=501&utm_source=pinterest&utm_medium=social")
                .contains("utm_content=" + variant(p, Platform.PINTEREST).utmContent());
        assertThat(variant(p, Platform.INSTAGRAM).linkUrl()).isNull();
        assertThat(variant(p, Platform.X).linkUrl())
                .isEqualTo(variant(p, Platform.X).shortUrl());
        assertThat(variant(p, Platform.PINTEREST).assets())
                .extracting(PostAdminApi.VariantAsset::assetId)
                .containsExactly(ownAsset);
    }

    @Test
    void unreviewedPostCannotEnterQueue() {
        PostView p = draft("it-queue-" + UUID.randomUUID());
        long v1 = p.variants().getFirst().variantId();
        assertThat(allTasks(p.postId())).isZero();
        // 草稿：直接排期被拒，写入器对未审核帖子写不进
        assertThatThrownBy(() -> posts.schedule(new ScheduleCommand(p.postId(), p.version(), null, REVIEWER)))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("GRW_NOT_APPROVED"));
        assertThat(queue.enqueue(1L, v1, LocalDateTime.now(), "AUTO", LocalDateTime.now()))
                .isZero();
        assertThat(allTasks(p.postId())).isZero();

        PostView inReview = posts.submitForReview(new SubmitCommand(p.postId(), p.version(), null, OPS));
        assertThat(inReview.status()).isEqualTo(PostStatus.IN_REVIEW);
        assertThat(allTasks(p.postId())).isZero();
        assertThatThrownBy(() -> posts.schedule(new ScheduleCommand(p.postId(), inReview.version(), null, REVIEWER)))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("GRW_NOT_APPROVED"));
        assertThat(queue.enqueue(2L, v1, LocalDateTime.now(), "AUTO", LocalDateTime.now()))
                .isZero();
        assertThat(allTasks(p.postId())).isZero();

        // 审核通过才写发布任务：三个平台，同一商品错开至少 2 小时
        PostView approved = posts.approve(new ReviewCommand(p.postId(), inReview.version(), "ok", REVIEWER));
        assertThat(approved.status()).isEqualTo(PostStatus.SCHEDULED);
        assertThat(approved.approvedBy()).isEqualTo(REVIEWER);
        assertThat(pendingTasks(p.postId())).isEqualTo(3L);
        List<Instant> due = new ArrayList<>(
                approved.variants().stream().map(VariantView::taskDueAt).toList());
        due.sort(Comparator.naturalOrder());
        for (int i = 1; i < due.size(); i++) {
            assertThat(Duration.between(due.get(i - 1), due.get(i))).isGreaterThanOrEqualTo(Duration.ofHours(2));
        }
        assertThat(jdbc.sql("SELECT COUNT(*) FROM grw_publish_task WHERE post_id = ? AND approved_by = ?")
                        .params(p.postId(), REVIEWER)
                        .query(Long.class)
                        .single())
                .isEqualTo(3L);

        // 改排期只对已审核通过的帖子
        PostView rescheduled = posts.schedule(new ScheduleCommand(
                p.postId(), approved.version(), Instant.now().plus(Duration.ofDays(2)), REVIEWER));
        assertThat(rescheduled.variants())
                .allSatisfy(v -> assertThat(v.taskDueAt()).isAfter(Instant.now().plus(Duration.ofDays(1))));
        assertThat(pendingTasks(p.postId())).isEqualTo(3L);

        // 审核通过后再编辑：撤出队列、回到草稿，须重新审核
        PostView edited = editText(rescheduled, Platform.X, "Cozy stoneware mug. Now $24.99.");
        assertThat(edited.status()).isEqualTo(PostStatus.DRAFT);
        assertThat(edited.approvedBy()).isNull();
        assertThat(pendingTasks(p.postId())).isZero();
        assertThat(queue.enqueue(3L, v1, LocalDateTime.now(), "AUTO", LocalDateTime.now()))
                .isZero();

        PostView again = posts.approve(new ReviewCommand(
                p.postId(),
                posts.submitForReview(new SubmitCommand(p.postId(), edited.version(), null, OPS))
                        .version(),
                null,
                REVIEWER));
        assertThat(again.status()).isEqualTo(PostStatus.SCHEDULED);
        assertThat(pendingTasks(p.postId())).isEqualTo(3L);
        assertThat(allTasks(p.postId())).isEqualTo(3L);
    }

    @Test
    void redLineTextBlocked() {
        aiExtra = " FDA approved.";
        PostView p = draft("it-redline-" + UUID.randomUUID());
        VariantView x = variant(p, Platform.X);
        assertThat(x.violations()).anySatisfy(i -> {
            assertThat(i.code()).isEqualTo("CONTENT");
            assertThat(i.detail()).isEqualTo("CERT_CLAIM");
            assertThat(x.text().substring(i.start(), i.end())).isEqualToIgnoringCase("FDA approved");
        });
        assertThatThrownBy(() -> posts.submitForReview(new SubmitCommand(p.postId(), p.version(), null, OPS)))
                .isInstanceOfSatisfying(BizException.class, e -> {
                    assertThat(e.code()).isEqualTo("GRW_CONTENT_VIOLATION");
                    assertThat(issues(e)).anySatisfy(i -> {
                        assertThat(i.detail()).isEqualTo("CERT_CLAIM");
                        assertThat(i.messageKey()).isEqualTo("AGT_CONTENT.CERT_CLAIM");
                    });
                });
        assertThat(posts.get(p.postId()).status()).isEqualTo(PostStatus.DRAFT);
        assertThat(posts.get(p.postId()).issues()).isNotEmpty();
        assertThat(allTasks(p.postId())).isZero();
    }

    @Test
    void priceMismatchBlocksSubmit() {
        PostView p = editText(draft("it-price-" + UUID.randomUUID()), Platform.X, "Cozy mug, now $19.99.");
        assertThatThrownBy(() -> posts.submitForReview(new SubmitCommand(p.postId(), p.version(), null, OPS)))
                .isInstanceOfSatisfying(BizException.class, e -> {
                    assertThat(e.code()).isEqualTo("GRW_PRICE_MISMATCH");
                    assertThat(issues(e)).anySatisfy(i -> {
                        assertThat(i.code()).isEqualTo("PRICE_MISMATCH");
                        assertThat(i.matched()).isEqualTo("$19.99");
                        assertThat(i.variantId())
                                .isEqualTo(variant(p, Platform.X).variantId());
                    });
                });
        // 当前售价与划线价都可以写
        PostView ok = editText(posts.get(p.postId()), Platform.X, "Cozy mug, was $29.99, now $24.99.");
        assertThat(posts.submitForReview(new SubmitCommand(ok.postId(), ok.version(), null, OPS))
                        .status())
                .isEqualTo(PostStatus.IN_REVIEW);
    }

    @Test
    void lowStockBlocksSubmit() {
        PostView p = draft("it-stock-" + UUID.randomUUID());
        stock = new BigDecimal("5");
        assertThatThrownBy(() -> posts.submitForReview(new SubmitCommand(p.postId(), p.version(), null, OPS)))
                .isInstanceOfSatisfying(BizException.class, e -> {
                    assertThat(e.code()).isEqualTo("GRW_STOCK_TOO_LOW");
                    assertThat(issues(e)).anySatisfy(i -> assertThat(i.refId()).isEqualTo(PRODUCT));
                });
    }

    @Test
    void unlicensedAssetBlocksSubmit() {
        PostView p = draft("it-asset-" + UUID.randomUUID());
        VariantView pin = variant(p, Platform.PINTEREST);
        // 只许站内的货源图：保存即被拒，原因来自素材库
        assertThatThrownBy(() -> posts.editVariant(new EditVariantCommand(
                        p.postId(),
                        pin.variantId(),
                        p.version(),
                        pin.accountId(),
                        pin.text(),
                        pin.hashtags(),
                        List.of(supplierAsset),
                        null,
                        null,
                        OPS)))
                .isInstanceOfSatisfying(BizException.class, e -> {
                    assertThat(e.code()).isEqualTo("GRW_ASSET_UNUSABLE");
                    assertThat(issues(e)).anySatisfy(i -> {
                        assertThat(i.refId()).isEqualTo(supplierAsset);
                        assertThat(i.detail()).isEqualTo("NOT_LICENSED");
                    });
                });
        // 已引用的自有图被撤销：提交被拒
        long own = assets.register(new RegisterAssetCommand(
                        "IMAGE",
                        "https://img.example.test/mug-own-" + UUID.randomUUID() + ".jpg",
                        null,
                        null,
                        null,
                        null,
                        AssetApi.SOURCE_OWN,
                        null,
                        null,
                        null,
                        null,
                        null,
                        OPS))
                .assetId();
        PostView withOwn = posts.editVariant(new EditVariantCommand(
                p.postId(),
                pin.variantId(),
                p.version(),
                pin.accountId(),
                pin.text(),
                pin.hashtags(),
                List.of(own),
                null,
                null,
                OPS));
        PostView submitted = posts.submitForReview(new SubmitCommand(withOwn.postId(), withOwn.version(), null, OPS));
        PostView approved = posts.approve(new ReviewCommand(submitted.postId(), submitted.version(), null, REVIEWER));
        assertThat(pendingTasks(p.postId())).isEqualTo(3L);
        AssetView a = assets.get(own);
        var change =
                assets.setLicense(new SetLicenseCommand(own, a.licenseScopes(), null, null, true, a.version(), OPS));
        List<Long> affected = change.affected().stream()
                .filter(u -> AssetApi.REF_POST_VARIANT.equals(u.refType()))
                .map(u -> Long.parseLong(u.refId()))
                .toList();
        assertThat(affected).contains(pin.variantId());
        assertThat(posts.revertForUnlicensedAssets(affected, OPS)).isEqualTo(1);
        PostView reverted = posts.get(approved.postId());
        assertThat(reverted.status()).isEqualTo(PostStatus.DRAFT);
        assertThat(pendingTasks(p.postId())).isZero();
        assertThatThrownBy(() ->
                        posts.submitForReview(new SubmitCommand(reverted.postId(), reverted.version(), null, OPS)))
                .isInstanceOfSatisfying(BizException.class, e -> {
                    assertThat(e.code()).isEqualTo("GRW_ASSET_UNUSABLE");
                    assertThat(issues(e)).anySatisfy(i -> assertThat(i.detail()).isEqualTo("REVOKED"));
                });
    }

    @Test
    void aiUnavailableGivesBlankTemplate() {
        STUB.mode(ClaudeApiStub.Mode.SERVER_ERROR);
        PostView p = draft("it-noai-" + UUID.randomUUID());
        assertThat(p.aiStatus()).isIn("UNAVAILABLE", "FALLBACK");
        assertThat(p.variants()).hasSize(3).allSatisfy(v -> {
            assertThat(v.text()).isEmpty();
            assertThat(v.shortLinkId()).isNotNull();
        });
    }
}
