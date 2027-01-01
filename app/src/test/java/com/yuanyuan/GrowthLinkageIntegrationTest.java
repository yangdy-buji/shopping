package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.agent.api.AssetApi;
import com.yuanyuan.agent.api.AssetApi.RegisterAssetCommand;
import com.yuanyuan.agent.api.InboxApi;
import com.yuanyuan.analytics.api.TrafficReportApi;
import com.yuanyuan.analytics.api.TrafficReportApi.ChannelRow;
import com.yuanyuan.analytics.application.DailyChannelStatsService;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.todo.TodoCountApi;
import com.yuanyuan.common.todo.TodoScope;
import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.aftersale.RefundedItem;
import com.yuanyuan.events.inventory.StockChanged;
import com.yuanyuan.events.product.OfferChangeType;
import com.yuanyuan.events.product.OfferChanged;
import com.yuanyuan.events.supply.SupplierCostChanged;
import com.yuanyuan.events.supply.SupplierProductDelisted;
import com.yuanyuan.events.trade.OrderLineBrief;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.growth.api.BioAdminApi;
import com.yuanyuan.growth.api.BioApi;
import com.yuanyuan.growth.api.BioApi.BioLink;
import com.yuanyuan.growth.api.ChannelCouponApi;
import com.yuanyuan.growth.api.ChannelCouponApi.ChannelCouponView;
import com.yuanyuan.growth.api.GroupSaleApi;
import com.yuanyuan.growth.api.GrowthAccountApi;
import com.yuanyuan.growth.api.GrowthError;
import com.yuanyuan.growth.api.Platform;
import com.yuanyuan.growth.api.PostAdminApi;
import com.yuanyuan.growth.api.PostAdminApi.EditVariantCommand;
import com.yuanyuan.growth.api.PostAdminApi.PostView;
import com.yuanyuan.growth.api.PostAdminApi.ReviewCommand;
import com.yuanyuan.growth.api.PostAdminApi.ScheduleCommand;
import com.yuanyuan.growth.api.PostAdminApi.SubmitCommand;
import com.yuanyuan.growth.api.PostAdminApi.VariantView;
import com.yuanyuan.growth.api.PostDraftApi;
import com.yuanyuan.growth.api.PostDraftApi.CreatePostDraftCommand;
import com.yuanyuan.growth.api.PostDraftApi.VariantTarget;
import com.yuanyuan.growth.api.PostPerformanceApi;
import com.yuanyuan.growth.api.PostPerformanceApi.PerformanceQuery;
import com.yuanyuan.growth.api.PostPerformanceApi.PostPerformance;
import com.yuanyuan.growth.api.PostPerformanceApi.VariantPerformance;
import com.yuanyuan.growth.api.PostStatus;
import com.yuanyuan.growth.api.PublishAdminApi;
import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.inventory.api.StockQueryApi.OfferStockView;
import com.yuanyuan.inventory.api.StockQueryApi.WarehouseStockView;
import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.product.api.PriceQueryApi;
import com.yuanyuan.product.api.PriceQueryApi.EffectivePriceQuery;
import com.yuanyuan.product.api.PriceQueryApi.EffectivePriceView;
import com.yuanyuan.product.api.ProductBuyerApi;
import com.yuanyuan.product.api.ProductBuyerApi.FamilyDetailView;
import com.yuanyuan.product.api.ProductBuyerApi.ProductCardView;
import com.yuanyuan.product.api.ProductBuyerApi.ProductDetailView;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.product.api.VariantOption;
import com.yuanyuan.promotion.api.Bearer;
import com.yuanyuan.promotion.api.BuyerCouponApi;
import com.yuanyuan.promotion.api.CouponPurpose;
import com.yuanyuan.promotion.api.CouponType;
import com.yuanyuan.promotion.api.CouponValidity;
import com.yuanyuan.promotion.api.Distribution;
import com.yuanyuan.promotion.api.PromotionAdminApi;
import com.yuanyuan.promotion.api.PromotionCalcApi;
import com.yuanyuan.promotion.api.PromotionError;
import com.yuanyuan.promotion.api.ScopeRule;
import com.yuanyuan.promotion.api.TemplateStatus;
import com.yuanyuan.promotion.api.ValidityType;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 引流联动与效果（平台 SPI 计划 G4，设计变更 platform-spi #754 起）。商品、价格、库存用可切换的替身（按商品 id 记在售与库存）；营销、分析用真实模块。
 *
 * <ul>
 *   <li>{@code delistPausesScheduledPosts}（主计划验收）：商品下架 → 其排期帖 PAUSED、未执行的发布任务撤出，另一个商品的帖子不受影响；
 *       重新上架 → 恢复建议（工作台待办）、帖子仍 PAUSED；运营重新排期后任务按当前版本写回；
 *   <li>{@code outOfStockPausesToo}：无货（StockChanged.inStock = false）同样暂停；同商品还有在售可售的 offer 时不暂停；
 *   <li>{@code supplyCostPauseAndSupplierDelistPauseToo}：供应链成本暂停、供应商下架（offer 仍在售）直接暂停；成本回落给恢复建议；
 *   <li>{@code reportShowsClicksOrdersRevenuePerPost}（主计划验收）：两个变体各自的短链点击与带对应 utm_content 的已支付订单 → 报表每个帖子的
 *       点击、订单、销售额与 analytics 直接查询一致，曝光取平台指标最新一天；
 *   <li>{@code channelCouponCreatedOnce}：重复生成只一个码、写进文案；码总次数 200、模板每人限 1；同一买家第二次兑换被营销拒绝；兑换归到帖子；
 *   <li>{@code bioShowsPublishedInstagramLinkAndHidesUnavailable}：Instagram 变体人工登记发布后 bio 页置顶它的短链（公开接口 s-maxage=300），
 *       过期与商品不可售的条目不显示，开关关闭为空；
 *   <li>{@code groupSaleFlowCountsPaidOrdersPerGroup}（cn-#168）：微信群群选从新建到发布，按群统计打开、付款与退款。
 * </ul>
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "shop.buyer.base-url=https://www.example.test"
        })
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class GrowthLinkageIntegrationTest {

    static final long OPS = 2L;
    static final long REVIEWER = 3L;
    static final AtomicLong PRODUCTS = new AtomicLong(7_100L);
    static final AtomicInteger HANDLES = new AtomicInteger();

    /** 商品 id → 在售；offer id = 商品 id + 100000。 */
    static final Map<Long, Boolean> ON_SHELF = new ConcurrentHashMap<>();

    static final Map<Long, BigDecimal> STOCK = new ConcurrentHashMap<>();

    /** 商品 id → 同款的其他规格；缺省只有自己一个规格。 */
    static final Map<Long, Long> SIBLING = new ConcurrentHashMap<>();

    static final Map<Long, String> PRICES = new ConcurrentHashMap<>();

    static long offerOf(long productId) {
        return productId + 100_000L;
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
                return ids.stream()
                        .filter(ON_SHELF::containsKey)
                        .map(id -> new ProductCardView(
                                id,
                                id + 1,
                                "Bladeless Neck Fan " + id,
                                null,
                                null,
                                "/p/neck-fan-" + (id + 1) + "?v=" + id,
                                ProductStatus.ACTIVE,
                                ON_SHELF.get(id),
                                offerOf(id),
                                false))
                        .toList();
            });
            when(m.getFamilyDetail(anyLong(), any(), any())).thenAnswer(inv -> {
                long pid = inv.getArgument(1);
                List<VariantOption> variants = Stream.of(pid, SIBLING.getOrDefault(pid, pid))
                        .distinct()
                        .map(id -> new VariantOption(
                                id,
                                "Variant " + id,
                                List.of(),
                                "v" + id,
                                ProductStatus.ACTIVE,
                                Boolean.TRUE.equals(ON_SHELF.get(id))))
                        .toList();
                ProductDetailView d = mock(ProductDetailView.class);
                when(d.siblings()).thenReturn(variants);
                return new FamilyDetailView(d, true);
            });
            return m;
        }

        @Bean
        @Primary
        OfferInternalApi fakeOffers() {
            OfferInternalApi m = mock(OfferInternalApi.class);
            when(m.listOnShelfOffersByProduct(anyLong())).thenAnswer(inv -> {
                long pid = inv.getArgument(0);
                if (!Boolean.TRUE.equals(ON_SHELF.get(pid))) {
                    return List.of();
                }
                OfferSnapshotView o = mock(OfferSnapshotView.class);
                when(o.offerId()).thenReturn(offerOf(pid));
                when(o.productId()).thenReturn(pid);
                when(o.giftOnly()).thenReturn(false);
                return List.of(o);
            });
            when(m.batchGetOfferSnapshot(anyList())).thenAnswer(inv -> {
                List<Long> offers = inv.getArgument(0);
                return offers.stream()
                        .map(id -> {
                            OfferSnapshotView o = mock(OfferSnapshotView.class);
                            when(o.offerId()).thenReturn(id);
                            when(o.productId()).thenReturn(id - 100_000L);
                            return o;
                        })
                        .toList();
            });
            return m;
        }

        @Bean
        @Primary
        PriceQueryApi fakePrices() {
            PriceQueryApi m = mock(PriceQueryApi.class);
            when(m.getEffectivePrices(any())).thenAnswer(inv -> {
                EffectivePriceQuery q = inv.getArgument(0);
                return q.items().stream()
                        .map(i -> new EffectivePriceView(
                                i.offerId(),
                                i.offerId() - 100_000L,
                                Money.usd(PRICES.getOrDefault(i.offerId() - 100_000L, "24.99")),
                                Money.usd("29.99"),
                                "SALE",
                                1L,
                                Money.usd("29.99"),
                                "WAS_PRICE",
                                null,
                                null))
                        .toList();
            });
            return m;
        }

        @Bean
        @Primary
        StockQueryApi fakeStock() {
            StockQueryApi m = mock(StockQueryApi.class);
            when(m.batchGetStock(anyList())).thenAnswer(inv -> {
                List<Long> offers = inv.getArgument(0);
                return offers.stream()
                        .map(o -> {
                            BigDecimal s = STOCK.getOrDefault(o - 100_000L, BigDecimal.ZERO);
                            return new OfferStockView(
                                    o,
                                    o - 100_000L,
                                    s,
                                    BigDecimal.ZERO,
                                    s.signum() > 0,
                                    List.of(new WarehouseStockView(
                                            1L,
                                            "W1",
                                            s.add(BigDecimal.ONE),
                                            BigDecimal.ZERO,
                                            BigDecimal.ZERO,
                                            BigDecimal.ZERO,
                                            BigDecimal.ONE)));
                        })
                        .toList();
            });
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
    PublishAdminApi publishAdmin;

    @Autowired
    PostPerformanceApi performance;

    @Autowired
    ChannelCouponApi coupons;

    @Autowired
    BioApi bio;

    @Autowired
    BioAdminApi bioAdmin;

    @Autowired
    TrafficReportApi traffic;

    @Autowired
    DailyChannelStatsService stats;

    @Autowired
    PromotionAdminApi promotion;

    @Autowired
    BuyerCouponApi buyerCoupons;

    @Autowired
    AssetApi assets;

    @Autowired
    List<TodoCountApi> todos;

    @Autowired
    ApplicationEventPublisher publisher;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    InboxApi inbox;

    @Autowired
    DbFeatureFlags flags;

    @Autowired
    GroupSaleApi groupSales;

    @org.springframework.test.context.bean.override.mockito.MockitoBean
    com.yuanyuan.common.storage.ObjectStorage storage;

    @LocalServerPort
    int port;

    final HttpClient http = HttpClient.newHttpClient();
    final AtomicLong ids = new AtomicLong(9_400_000L);
    long image;

    @BeforeAll
    void setUp() {
        flag(true, "growth.enabled", "agent.assets", "growth.offer-pause", "growth.bio", "growth.channel-coupon");
        flag(false, "growth.ai-creative");
        String sha = HexFormat.of()
                .formatHex(UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8))
                .substring(0, 64);
        image = assets.register(new RegisterAssetCommand(
                        "IMAGE",
                        null,
                        "assets/" + sha + ".png",
                        sha,
                        1080,
                        1350,
                        AssetApi.SOURCE_OWN,
                        null,
                        null,
                        "template render",
                        null,
                        null,
                        OPS))
                .assetId();
    }

    @BeforeEach
    void reset() {
        when(storage.publicUrl(anyString())).thenAnswer(inv -> "https://static.example.test/" + inv.getArgument(0));
        flag(true, "growth.enabled", "growth.offer-pause", "growth.bio", "growth.channel-coupon", "agent.gateway");
    }

    // ---------------------------------------------------------------- 1. 商品不可售暂停

    /** AGW（G4 #762 遗留）：恢复可售的建议写收件箱（post.resume，L1，来源 ROLE:system），在收件箱批准 = 重新排期。 */
    @Test
    void resumeSuggestionGoesToInbox() {
        long a = product();
        PostView pa = approved(a, Map.of(Platform.FACEBOOK, account(Platform.FACEBOOK, false)));
        ON_SHELF.put(a, false);
        publish(offerChanged(a, OfferChangeType.OFF_SHELF));
        await().atMost(Duration.ofSeconds(20))
                .until(() -> posts.get(pa.postId()).status() == PostStatus.PAUSED);
        assertThat(inbox.pending("post.resume", "post:" + pa.postId())).isEmpty();

        ON_SHELF.put(a, true);
        publish(offerChanged(a, OfferChangeType.ON_SHELF));
        await().atMost(Duration.ofSeconds(20))
                .until(() ->
                        !inbox.pending("post.resume", "post:" + pa.postId()).isEmpty());
        InboxApi.InboxItemView item =
                inbox.pending("post.resume", "post:" + pa.postId()).getFirst();
        assertThat(item.type()).isEqualTo("PREPARED");
        assertThat(item.level().name()).isEqualTo("L1");
        assertThat(item.source()).isEqualTo("ROLE:system");
        assertThat(posts.get(pa.postId()).status()).isEqualTo(PostStatus.PAUSED);

        inbox.approve(item.id(), REVIEWER);
        PostView resumed = posts.get(pa.postId());
        assertThat(resumed.status()).isEqualTo(PostStatus.SCHEDULED);
        assertThat(tasks(pa.postId(), "PENDING")).isEqualTo(1);
    }

    @Test
    void delistPausesScheduledPosts() {
        long a = product();
        long b = product();
        PostView pa = approved(
                a,
                Map.of(
                        Platform.PINTEREST, account(Platform.PINTEREST, false),
                        Platform.FACEBOOK, account(Platform.FACEBOOK, false)));
        PostView pb = approved(b, Map.of(Platform.FACEBOOK, account(Platform.FACEBOOK, false)));
        assertThat(pa.status()).isEqualTo(PostStatus.SCHEDULED);
        assertThat(tasks(pa.postId(), "PENDING")).isEqualTo(2);

        // 下架：先改替身（product 模块先改状态再发事件），再发 OfferChanged
        ON_SHELF.put(a, false);
        publish(offerChanged(a, OfferChangeType.OFF_SHELF));
        await().atMost(Duration.ofSeconds(20))
                .until(() -> posts.get(pa.postId()).status() == PostStatus.PAUSED);
        PostView paused = posts.get(pa.postId());
        assertThat(paused.pauseReason()).isEqualTo("OFF_SHELF:" + a);
        assertThat(paused.pausedAt()).isNotNull();
        assertThat(paused.resumeSuggestedAt()).isNull();
        assertThat(paused.variants())
                .allSatisfy(v -> assertThat(v.publishStatus()).isEqualTo("PAUSED"));
        assertThat(tasks(pa.postId(), "PENDING")).isZero();
        assertThat(tasks(pa.postId(), "CANCELLED")).isEqualTo(2);
        assertThat(paused.version()).isEqualTo(pa.version()); // 不改 version
        // 另一个商品的帖子不受影响
        assertThat(posts.get(pb.postId()).status()).isEqualTo(PostStatus.SCHEDULED);
        assertThat(tasks(pb.postId(), "PENDING")).isEqualTo(1);
        LocalDateTime pausedAt = pausedAtOf(pa.postId());

        // 重新上架：只建议恢复，仍为 PAUSED
        ON_SHELF.put(a, true);
        publish(offerChanged(a, OfferChangeType.ON_SHELF));
        await().atMost(Duration.ofSeconds(20))
                .until(() -> posts.get(pa.postId()).resumeSuggestedAt() != null);
        PostView suggested = posts.get(pa.postId());
        assertThat(suggested.status()).isEqualTo(PostStatus.PAUSED);
        assertThat(suggested.variants())
                .allSatisfy(v -> assertThat(v.publishStatus()).isEqualTo("PAUSED"));
        assertThat(tasks(pa.postId(), "PENDING")).isZero();
        assertThat(pausedAtOf(pa.postId())).isEqualTo(pausedAt);
        assertThat(todo("GROWTH_RESUME_SUGGESTED")).isPositive();

        // 普通改排期不接受暂停的帖子；运营一键重新排期 → 重跑检查后写回任务（任务版本 = 帖子当前版本，执行器不会当成审核后改过）
        assertThatThrownBy(() -> posts.schedule(new ScheduleCommand(pa.postId(), suggested.version(), null, REVIEWER)))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo(GrowthError.GRW_NOT_APPROVED.code()));
        PostView resumed = posts.resume(new ScheduleCommand(pa.postId(), suggested.version(), null, REVIEWER));
        assertThat(resumed.status()).isEqualTo(PostStatus.SCHEDULED);
        assertThat(resumed.pauseReason()).isNull();
        assertThat(resumed.approvedBy()).isEqualTo(REVIEWER);
        assertThat(resumed.variants())
                .allSatisfy(v -> assertThat(v.publishStatus()).isEqualTo("QUEUED"));
        assertThat(tasks(pa.postId(), "PENDING")).isEqualTo(2);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM grw_publish_task WHERE post_id = ? AND post_version <> ?")
                        .params(pa.postId(), resumed.version())
                        .query(Long.class)
                        .single())
                .isZero();
        // 改排期同样按当前版本写任务（G4 修正 G2 的先写后增）
        PostView moved = posts.schedule(new ScheduleCommand(
                pa.postId(), resumed.version(), Instant.now().plus(Duration.ofDays(1)), REVIEWER));
        assertThat(jdbc.sql("SELECT COUNT(*) FROM grw_publish_task WHERE post_id = ? AND post_version <> ?")
                        .params(pa.postId(), moved.version())
                        .query(Long.class)
                        .single())
                .isZero();
        // 不是 PAUSED 的帖子不能 resume
        assertThatThrownBy(() -> posts.resume(new ScheduleCommand(pa.postId(), moved.version(), null, REVIEWER)))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo(GrowthError.GRW_POST_STATE.code()));
    }

    @Test
    void outOfStockPausesToo() {
        long c = product();
        PostView p = approved(c, Map.of(Platform.FACEBOOK, account(Platform.FACEBOOK, false)));
        // 还有库存时收到无货事件（例如另一个 offer）：按商品重判仍可售，不暂停
        String first = DomainEvent.newEventId();
        publish(new StockChanged(first, String.valueOf(offerOf(c)), Instant.now(), offerOf(c), c, 1, false, null));
        awaitConsumed(first);
        assertThat(posts.get(p.postId()).status()).isEqualTo(PostStatus.SCHEDULED);
        STOCK.put(c, BigDecimal.ZERO);
        String second = DomainEvent.newEventId();
        publish(new StockChanged(second, String.valueOf(offerOf(c)), Instant.now(), offerOf(c), c, 1, false, null));
        awaitConsumed(second);
        PostView paused = posts.get(p.postId());
        assertThat(paused.status()).isEqualTo(PostStatus.PAUSED);
        assertThat(paused.pauseReason()).isEqualTo("OUT_OF_STOCK:" + c);
        assertThat(tasks(p.postId(), "PENDING")).isZero();

        // 开关关闭：不处理、不登记消费
        long d = product();
        PostView q = approved(d, Map.of(Platform.FACEBOOK, account(Platform.FACEBOOK, false)));
        flag(false, "growth.offer-pause");
        STOCK.put(d, BigDecimal.ZERO);
        String eventId = DomainEvent.newEventId();
        publish(new StockChanged(eventId, String.valueOf(offerOf(d)), Instant.now(), offerOf(d), d, 1, false, null));
        // 开关关闭不登记消费：等一会儿，帖子保持排期、没有消费记录
        await().during(Duration.ofSeconds(2))
                .atMost(Duration.ofSeconds(4))
                .until(() -> posts.get(q.postId()).status() == PostStatus.SCHEDULED);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM consumed_event WHERE event_id = ?")
                        .param(eventId)
                        .query(Long.class)
                        .single())
                .isZero();
        assertThat(posts.get(q.postId()).status()).isEqualTo(PostStatus.SCHEDULED);
    }

    @Test
    void supplyCostPauseAndSupplierDelistPauseToo() {
        // 供应链的成本暂停与供应商下架在一期不会让 offer 下架（没有消费方），引流直接按 offerIds 对应的商品暂停
        long e = product();
        PostView p = approved(e, Map.of(Platform.FACEBOOK, account(Platform.FACEBOOK, false)));
        String paused = DomainEvent.newEventId();
        publish(new SupplierCostChanged(
                paused,
                "ext-v1",
                Instant.now(),
                9L,
                91L,
                "ext-v1",
                Money.usd("5.00"),
                Money.usd("6.00"),
                new BigDecimal("0.2"),
                true,
                List.of(offerOf(e)),
                "dropship.self.vsmall.2c"));
        awaitConsumed(paused);
        PostView after = posts.get(p.postId());
        assertThat(after.status()).isEqualTo(PostStatus.PAUSED);
        assertThat(after.pauseReason()).isEqualTo("COST_PAUSED:" + e);
        assertThat(tasks(p.postId(), "PENDING")).isZero();
        // 成本回落（paused = false）且商品可售 → 建议重新排期
        String back = DomainEvent.newEventId();
        publish(new SupplierCostChanged(
                back,
                "ext-v1",
                Instant.now(),
                9L,
                91L,
                "ext-v1",
                Money.usd("6.00"),
                Money.usd("5.10"),
                new BigDecimal("-0.15"),
                false,
                List.of(offerOf(e)),
                "dropship.self.vsmall.2c"));
        awaitConsumed(back);
        assertThat(posts.get(p.postId()).resumeSuggestedAt()).isNotNull();

        long f = product();
        PostView q = approved(f, Map.of(Platform.FACEBOOK, account(Platform.FACEBOOK, false)));
        String delisted = DomainEvent.newEventId();
        publish(new SupplierProductDelisted(
                delisted,
                "ext-p1",
                Instant.now(),
                9L,
                92L,
                "ext-p1",
                List.of("ext-v2"),
                List.of(offerOf(f)),
                "dropship.self.vsmall.2c"));
        awaitConsumed(delisted);
        assertThat(posts.get(q.postId()).pauseReason()).isEqualTo("SUPPLIER_DELISTED:" + f);
    }

    // ---------------------------------------------------------------- 2. 帖子效果报表

    @Test
    void reportShowsClicksOrdersRevenuePerPost() {
        long pid = product();
        PostView p1 = draft(pid, Map.of(Platform.FACEBOOK, account(Platform.FACEBOOK, false)));
        PostView p2 = draft(pid, Map.of(Platform.X, account(Platform.X, false)));
        VariantView v1 = p1.variants().getFirst();
        VariantView v2 = p2.variants().getFirst();
        LocalDate day = stats.today().minusDays(2);
        LocalDateTime base = DailyChannelStatsService.startOf(day).plusHours(3);
        published(v1.variantId(), base.minusDays(1));
        published(v2.variantId(), base.minusDays(1));

        clicks(v1.shortLinkId(), base, 7);
        clicks(v2.shortLinkId(), base, 3);
        String c1 = v1.utmContent();
        String c2 = v2.utmContent();
        order("G4A" + v1.variantId(), base, "facebook", c1, "40.00");
        order("G4B" + v1.variantId(), base.plusMinutes(5), "facebook", c1, "15.50");
        order("G4C" + v2.variantId(), base.plusMinutes(9), "x", c2, "22.00");
        metrics(v1.variantId(), day.minusDays(1), 800, 30);
        metrics(v1.variantId(), day, 1200, 45);
        metrics(v1.variantId(), day.plusDays(1), 9999, 99); // 区间之后，不取
        stats.recompute(day);

        List<PostPerformance> rows = performance.byPost(new PerformanceQuery(day, day, null, null, null, pid));
        assertThat(rows).extracting(PostPerformance::postId).containsExactly(p1.postId(), p2.postId());
        Map<String, ChannelRow> direct = new java.util.HashMap<>();
        traffic.channels(day, day, TrafficReportApi.Model.LAST_NON_DIRECT, TrafficReportApi.Level.CONTENT)
                .forEach(r -> direct.put(r.content(), r));
        for (PostPerformance r : rows) {
            String content = r.variants().getFirst().utmContent();
            ChannelRow d = direct.get(content);
            assertThat(d).as(content).isNotNull();
            assertThat(r.metrics().linkClicks()).isEqualTo(d.clicks());
            assertThat(r.metrics().orders()).isEqualByComparingTo(d.orders());
            assertThat(r.metrics().revenue()).isEqualTo(d.revenue());
        }
        PostPerformance r1 = rows.getFirst();
        assertThat(r1.metrics().linkClicks()).isEqualTo(7);
        assertThat(r1.metrics().orders()).isEqualByComparingTo("2");
        assertThat(r1.metrics().revenue()).isEqualTo(Money.usd("55.50"));
        assertThat(r1.metrics().impressions()).isEqualTo(1200);
        assertThat(r1.metrics().engagements()).isEqualTo(45);
        PostPerformance r2 = rows.get(1);
        assertThat(r2.metrics().linkClicks()).isEqualTo(3);
        assertThat(r2.metrics().orders()).isEqualByComparingTo("1");
        assertThat(r2.metrics().revenue()).isEqualTo(Money.usd("22.00"));

        // 按平台筛选、按变体
        assertThat(performance.byVariant(new PerformanceQuery(day, day, null, null, Platform.X, pid)))
                .extracting(VariantPerformance::variantId)
                .containsExactly(v2.variantId());
        // 首次访问模型同样能切换（这里三种模型同一来源，结果一致）
        assertThat(performance
                        .byPost(new PerformanceQuery(
                                day, day, PostPerformanceApi.AttributionModel.FIRST, null, null, pid))
                        .getFirst()
                        .metrics()
                        .revenue())
                .isEqualTo(Money.usd("55.50"));
    }

    // ---------------------------------------------------------------- 3. 渠道券码

    @Test
    void channelCouponCreatedOnce() {
        long pid = product();
        long template = template(1);
        PostView p = draft(
                pid,
                Map.of(
                        Platform.FACEBOOK, account(Platform.FACEBOOK, false),
                        Platform.PINTEREST, account(Platform.PINTEREST, false)));
        List<ChannelCouponView> first =
                coupons.issueForPost(new ChannelCouponApi.IssueCouponCommand(p.postId(), p.version(), template, OPS));
        assertThat(first).hasSize(2);
        PostView after = posts.get(p.postId());
        assertThat(after.version()).isGreaterThan(p.version());
        // 重复生成（同一变体重复保存）：只一个码，文案不重复追加
        List<ChannelCouponView> again = coupons.issueForPost(
                new ChannelCouponApi.IssueCouponCommand(p.postId(), after.version(), template, OPS));
        assertThat(again)
                .extracting(ChannelCouponView::code)
                .containsExactlyInAnyOrderElementsOf(
                        first.stream().map(ChannelCouponView::code).toList());
        assertThat(jdbc.sql("SELECT COUNT(*) FROM grw_channel_coupon WHERE post_id = ?")
                        .param(p.postId())
                        .query(Long.class)
                        .single())
                .isEqualTo(2L);
        PostView twice = posts.get(p.postId());
        for (VariantView v : twice.variants()) {
            String code = first.stream()
                    .filter(c -> c.variantId() == v.variantId())
                    .findFirst()
                    .orElseThrow()
                    .code();
            assertThat(code).startsWith("VS").hasSize(8);
            assertThat(v.text()).contains("Use code " + code + " at checkout.");
            assertThat(v.text().indexOf(code)).isEqualTo(v.text().lastIndexOf(code));
            Map<String, Object> row = jdbc.sql("SELECT kind, max_redemptions, batch_no FROM promo_code WHERE code = ?")
                    .param(code)
                    .query()
                    .singleRow();
            assertThat(row.get("kind")).isEqualTo("PUBLIC");
            assertThat(((Number) row.get("max_redemptions")).intValue()).isEqualTo(200);
            assertThat(row.get("batch_no")).isEqualTo("grw-" + Long.toString(v.variantId(), 36));
        }
        assertThat(promotion.getTemplate(1L, template).perUserLimit()).isEqualTo(1);

        // 买家兑换：第一次成功、第二次被现有每人限 1 拒绝；兑换次数归到帖子
        ChannelCouponView fb = first.stream()
                .filter(c -> c.platform() == Platform.FACEBOOK)
                .findFirst()
                .orElseThrow();
        long buyer = ids.incrementAndGet();
        PromotionCalcApi.ClientContext device = new PromotionCalcApi.ClientContext("g4-dev-" + buyer, "10.0.0.4");
        buyerCoupons.redeemCode(new BuyerCouponApi.RedeemCodeCommand("g4r1-" + buyer, buyer, fb.code(), device, null));
        assertThatThrownBy(() -> buyerCoupons.redeemCode(
                        new BuyerCouponApi.RedeemCodeCommand("g4r2-" + buyer, buyer, fb.code(), device, null)))
                .isInstanceOfSatisfying(
                        BizException.class,
                        // 现有逻辑：同一买家已兑换过该码（每人限 1）→ PROMO_CODE_INVALID（alreadyUsed）
                        e -> assertThat(e.code()).isEqualTo(PromotionError.PROMO_CODE_INVALID.code()));
        assertThat(coupons.ofPost(p.postId()))
                .filteredOn(c -> c.variantId() == fb.variantId())
                .singleElement()
                .satisfies(c -> assertThat(c.redemptions()).isEqualTo(1));
        published(fb.variantId(), LocalDateTime.now(ZoneOffset.UTC).minusMinutes(1));
        LocalDate today = stats.today();
        assertThat(performance.byVariant(new PerformanceQuery(today, today, null, null, Platform.FACEBOOK, pid)))
                .filteredOn(v -> v.variantId() == fb.variantId())
                .singleElement()
                .satisfies(v -> {
                    assertThat(v.couponCode()).isEqualTo(fb.code());
                    assertThat(v.metrics().couponRedemptions()).isEqualTo(1);
                });

        // 每人限 2 的模板不能用（公开码防滥用）；提交审核后不能再生成（码写进文案）
        long loose = template(2);
        PostView other = draft(pid, Map.of(Platform.FACEBOOK, account(Platform.FACEBOOK, false)));
        assertThatThrownBy(() -> coupons.issueForPost(
                        new ChannelCouponApi.IssueCouponCommand(other.postId(), other.version(), loose, OPS)))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(GrowthError.GRW_COUPON_TEMPLATE_INVALID.code()));
        flag(false, "growth.channel-coupon");
        assertThatThrownBy(() -> coupons.issueForPost(
                        new ChannelCouponApi.IssueCouponCommand(other.postId(), other.version(), template, OPS)))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(GrowthError.GRW_COUPON_DISABLED.code()));
    }

    // ---------------------------------------------------------------- 4. link-in-bio

    @Test
    void bioShowsPublishedInstagramLinkAndHidesUnavailable() throws Exception {
        long pid = product();
        long ig = account(Platform.INSTAGRAM, true); // 预热期：人工发
        String handle = handleOf(ig);
        PostView p = approved(pid, Map.of(Platform.INSTAGRAM, ig));
        VariantView v = p.variants().getFirst();
        assertThat(v.linkUrl()).isNull(); // Instagram 正文不放链接，走 bio
        jdbc.sql("UPDATE grw_publish_task SET status = 'MANUAL_DUE' WHERE variant_id = ?")
                .param(v.variantId())
                .update();
        publishAdmin.markManualPublished(v.variantId(), "https://www.instagram.com/p/g4test/", OPS);
        // 自动置顶一条（按变体唯一）
        assertThat(jdbc.sql("SELECT COUNT(*) FROM grw_bio_entry WHERE variant_id = ?")
                        .param(v.variantId())
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);

        BioApi.BioPage page = bio.entries("@" + handle.toUpperCase());
        assertThat(page.handle()).isEqualTo(handle);
        assertThat(page.entries()).singleElement().satisfies(e -> {
            assertThat(e.url()).isEqualTo(v.shortUrl());
            assertThat(e.imageUrl()).startsWith("https://static.example.test/assets/");
        });
        // 公开接口：短链与 CDN 缓存 5 分钟
        HttpResponse<String> res = http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/buyer/v1/growth/bio/" + handle))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(res.statusCode()).isEqualTo(200);
        assertThat(res.headers().firstValue("Cache-Control").orElse("")).contains("s-maxage=300");
        assertThat(res.body()).contains(v.shortUrl());
        // 不存在的账号名：404（不渲染以任意名字为标题的空壳页）
        HttpResponse<String> unknown = http.send(
                HttpRequest.newBuilder(
                                URI.create("http://localhost:" + port + "/api/buyer/v1/growth/bio/no-such-" + handle))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(unknown.statusCode()).isEqualTo(404);
        assertThat(bio.hasPage("@" + handle.toUpperCase())).isTrue();
        assertThat(bio.hasPage("no-such-" + handle)).isFalse();

        // 手工条目：已过期的不显示；有效的显示，链接是新建的追踪短链
        BioAdminApi.BioEntryView expired = bioAdmin.create(new BioAdminApi.CreateBioEntryCommand(
                ig,
                "Last week's deal",
                null,
                "/c/kitchen",
                null,
                5,
                Instant.now().minus(Duration.ofDays(10)),
                Instant.now().minus(Duration.ofDays(3)),
                OPS));
        BioAdminApi.BioEntryView live = bioAdmin.create(new BioAdminApi.CreateBioEntryCommand(
                ig, "Shop all fans", null, "/search?q=fan", null, 10, null, null, OPS));
        assertThat(expired.visible()).isFalse();
        assertThat(live.shortUrl()).isNotBlank().isNotEqualTo(v.shortUrl());
        assertThat(bio.entries(handle).entries())
                .extracting(BioLink::url)
                .containsExactly(v.shortUrl(), live.shortUrl());

        // 商品不可售：引用它的条目隐藏
        ON_SHELF.put(pid, false);
        assertThat(bio.entries(handle).entries()).extracting(BioLink::url).containsExactly(live.shortUrl());
        ON_SHELF.put(pid, true);

        // 隐藏与开关关闭
        bioAdmin.update(new BioAdminApi.UpdateBioEntryCommand(
                live.entryId(), live.version(), null, null, null, null, "HIDDEN", OPS));
        assertThat(bio.entries(handle).entries()).extracting(BioLink::url).containsExactly(v.shortUrl());
        flag(false, "growth.bio");
        assertThat(bio.entries(handle).entries()).isEmpty();
        assertThat(bio.entries(null).entries()).isEmpty();
    }

    // ---------------------------------------------------------------- 微信群群选（cn-#168）

    /** 后台新建到发布、按群分享码的买家页、付款后进购买记录与统计、部分与全额退款后更新；不是从群选下的订单不受影响。 */
    @Test
    void groupSaleFlowCountsPaidOrdersPerGroup() throws Exception {
        String base = "/api/admin/v1/growth/group-sales";
        var admin = AftersaleFlowIntegrationTest.AdminClient.login(port, "admin@example.test", "Test-Admin-Password-1");
        List<Long> pids = List.of(product(), product(), product());
        String productIds = "[\"" + pids.get(0) + "\",\"" + pids.get(1) + "\",\"" + pids.get(2) + "\"]";
        String endsAt = Instant.now().plus(Duration.ofDays(2)).toString();
        String fields = "\"title\":\"Storage picks\",\"endsAt\":\"" + endsAt + "\",\"productIds\":" + productIds;

        var draft = admin.ok("POST", base, "{" + fields + "}");
        String id = draft.get("saleId").asString();
        assertThat(draft.get("status").asString()).isEqualTo("DRAFT");
        assertThat(draft.get("items")).hasSize(3);
        assertThat(draft.get("items").get(0).get("price").asString()).isEqualTo("24.99");
        // 没有卡片图和群：不能发布
        assertThat(admin.send("POST", base + "/" + id + "/publish", "{\"version\":0}")
                        .body())
                .contains("GRW_GROUP_SALE_NOT_READY");
        // 卡片图只收本站上传的
        assertThat(admin.send(
                                "PUT",
                                base + "/" + id,
                                "{\"version\":0," + fields + ",\"cardImageUrl\":\"https://evil.test/a.jpg\"}")
                        .statusCode())
                .isEqualTo(400);
        var saved = admin.ok(
                "PUT",
                base + "/" + id,
                "{\"version\":0," + fields
                        + ",\"cardImageUrl\":\"https://static.example.test/product/2026/12/card.jpg\"}");
        assertThat(saved.get("cardStale").asBoolean()).isFalse();
        // 没传配送方式：两种都开放
        assertThat(saved.get("deliveryModes").toString()).isEqualTo("[\"EXPRESS\",\"PICKUP\"]");
        assertThat(admin.send("PUT", base + "/" + id, "{\"version\":1," + fields + ",\"deliveryModes\":[]}")
                        .statusCode())
                .isEqualTo(400);
        // 旧版本号：冲突
        assertThat(admin.send("PUT", base + "/" + id, "{\"version\":0," + fields + "}")
                        .body())
                .contains("GRW_GROUP_SALE_CHANGED");

        admin.ok("POST", base + "/" + id + "/channels", "{\"name\":\"Regulars\"}");
        assertThat(admin.send("POST", base + "/" + id + "/channels", "{\"name\":\"regulars\"}")
                        .body())
                .contains("GRW_GROUP_SALE_CHANNEL_TAKEN");
        var channels = admin.ok("POST", base + "/" + id + "/channels", "{\"name\":\"New\"}")
                .get("channels");
        String code = channels.get(0).get("code").asString();
        String other = channels.get(1).get("code").asString();
        // 测试环境没配小程序：取不到小程序码
        assertThat(admin.send(
                                "GET",
                                base + "/" + id + "/channels/"
                                        + channels.get(0).get("channelId").asString() + "/qr-code",
                                null)
                        .body())
                .contains("GRW_GROUP_SALE_QR_UNAVAILABLE");

        // 没发布：买家看不到
        assertThat(buyer("GET", "/group-sales/" + code).statusCode()).isEqualTo(404);
        int version = saved.get("version").asInt();
        assertThat(admin.ok("POST", base + "/" + id + "/publish", "{\"version\":" + version + "}")
                        .get("status")
                        .asString())
                .isEqualTo("PUBLISHED");
        assertThat(buyer("GET", "/group-sales/" + code).body())
                .contains("\"open\":true")
                .contains("\"offerId\":\"" + offerOf(pids.get(0)) + "\"")
                .contains("\"amount\":\"24.99\"");
        // 同款加一个更便宜的颜色：要先选规格，价格取最低的；选中的那款没货了，整款仍可买
        assertThat(buyer("GET", "/group-sales/" + code).body()).doesNotContain("\"singleOffer\":false");
        long blue = product();
        PRICES.put(blue, "19.99");
        SIBLING.put(pids.get(0), blue);
        STOCK.put(pids.get(0), BigDecimal.ZERO);
        assertThat(buyer("GET", "/group-sales/" + code).body())
                .contains("\"productId\":\"" + pids.get(0) + "\"")
                .contains("\"amount\":\"19.99\"")
                .contains("\"singleOffer\":false")
                .doesNotContain("\"available\":false")
                .doesNotContain("\"priceVaries\":true");
        STOCK.put(pids.get(0), new BigDecimal("100"));
        assertThat(buyer("GET", "/group-sales/" + code).body()).contains("\"priceVaries\":true");
        assertThat(admin.ok("GET", base + "/" + id, null).get("cardStale").asBoolean())
                .isTrue();
        assertThat(buyer("GET", "/group-sales/nosuchcode").statusCode()).isEqualTo(404);
        assertThat(postOpen(code)).isEqualTo(204);

        // 两张子单一次下单，归到第一个群；重复归因不重复计
        String no = "GS" + System.nanoTime();
        List<String> orderNos = List.of(no + "A", no + "B");
        groupSales.attributeOrders(code, no, orderNos);
        groupSales.attributeOrders(other, no, orderNos);
        groupSales.attributeOrders("nosuchcode", no, orderNos);
        assertThat(buyer("GET", "/group-sales/" + code + "/purchases").body()).contains("\"total\":0");
        long item = System.nanoTime();
        publish(orderPaid(no + "A", no, item, "2", "49.98"));
        publish(orderPaid(no + "B", no, item + 1, "1", "24.99"));
        publish(orderPaid(no + "X", no + "X", item + 2, "1", "24.99")); // 不是从群选下的
        await().atMost(Duration.ofSeconds(20))
                .until(() ->
                        groupStats(admin, base, id, 0).get("sales").asString().equals("74.97"));
        var stats = groupStats(admin, base, id, 0);
        assertThat(stats.get("opens").asInt()).isEqualTo(1);
        assertThat(stats.get("orders").asInt()).isEqualTo(1);
        assertThat(groupStats(admin, base, id, 1).get("orders").asInt()).isZero();
        assertThat(buyer("GET", "/group-sales/" + code + "/purchases").body())
                .contains("\"total\":1")
                .contains("\"seq\":1")
                .contains("\"quantity\":\"2\"")
                .doesNotContain("userId");
        assertThat(buyer("GET", "/group-sales/" + other + "/purchases").body()).contains("\"total\":0");

        // 退一件：金额减掉、记录里数量变 1；全部退完：不再计入
        publish(refunded(no + "A", no, item, "1", "24.99"));
        await().atMost(Duration.ofSeconds(20))
                .until(() ->
                        groupStats(admin, base, id, 0).get("sales").asString().equals("49.98"));
        assertThat(buyer("GET", "/group-sales/" + code + "/purchases").body()).doesNotContain("\"quantity\":\"2\"");
        publish(refunded(no + "A", no, item, "1", "24.99"));
        publish(refunded(no + "B", no, item + 1, "1", "24.99"));
        await().atMost(Duration.ofSeconds(20))
                .until(() -> groupStats(admin, base, id, 0).get("orders").asInt() == 0);
        assertThat(buyer("GET", "/group-sales/" + code + "/purchases").body()).contains("\"total\":0");
        assertThat(admin.ok("GET", base, null).toString()).contains("Storage picks");

        // 只开放自提：页面返回，选快递的结算被拒；没传时不变；码无效不拦
        groupSales.requireDeliveryMode(code, GroupSaleApi.EXPRESS);
        version = admin.ok(
                        "PUT",
                        base + "/" + id,
                        "{\"version\":" + (version + 1) + "," + fields
                                + ",\"cardImageUrl\":\"https://static.example.test/product/2026/12/card.jpg\""
                                + ",\"deliveryModes\":[\"PICKUP\"]}")
                .get("version")
                .asInt();
        assertThat(buyer("GET", "/group-sales/" + code).body()).contains("\"deliveryModes\":[\"PICKUP\"]");
        groupSales.requireDeliveryMode(code, GroupSaleApi.PICKUP);
        groupSales.requireDeliveryMode("nosuchcode", GroupSaleApi.EXPRESS);
        assertThatThrownBy(() -> groupSales.requireDeliveryMode(code, GroupSaleApi.EXPRESS))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(GrowthError.GRW_GROUP_SALE_PICKUP_ONLY.code()));

        // 卖家勾了即时配送才放行；开着几种时提示改选其他方式（cn-#170）
        assertThatThrownBy(() -> groupSales.requireDeliveryMode(code, GroupSaleApi.INSTANT))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(GrowthError.GRW_GROUP_SALE_PICKUP_ONLY.code()));
        version = admin.ok(
                        "PUT",
                        base + "/" + id,
                        "{\"version\":" + version + "," + fields
                                + ",\"cardImageUrl\":\"https://static.example.test/product/2026/12/card.jpg\""
                                + ",\"deliveryModes\":[\"INSTANT\",\"PICKUP\"]}")
                .get("version")
                .asInt();
        assertThat(buyer("GET", "/group-sales/" + code).body()).contains("\"deliveryModes\":[\"PICKUP\",\"INSTANT\"]");
        groupSales.requireDeliveryMode(code, GroupSaleApi.INSTANT);
        assertThatThrownBy(() -> groupSales.requireDeliveryMode(code, GroupSaleApi.EXPRESS))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(GrowthError.GRW_GROUP_SALE_MODE_UNAVAILABLE.code()));

        // 一期只放一件也能发布；只开快递时选自提被拒
        var single = admin.ok(
                "POST",
                base,
                "{\"title\":\"One pick\",\"endsAt\":\"" + endsAt + "\",\"productIds\":[\"" + pids.get(1)
                        + "\"],\"cardImageUrl\":\"https://static.example.test/product/2026/12/card.jpg\""
                        + ",\"deliveryModes\":[\"EXPRESS\"]}");
        String singleId = single.get("saleId").asString();
        String singleCode = admin.ok("POST", base + "/" + singleId + "/channels", "{\"name\":\"Regulars\"}")
                .get("channels")
                .get(0)
                .get("code")
                .asString();
        // 草稿不拦
        groupSales.requireDeliveryMode(singleCode, GroupSaleApi.PICKUP);
        admin.ok("POST", base + "/" + singleId + "/publish", "{\"version\":0}");
        assertThat(buyer("GET", "/group-sales/" + singleCode).body())
                .contains("\"deliveryModes\":[\"EXPRESS\"]")
                .doesNotContain("\"pickupStore\":{");
        assertThatThrownBy(() -> groupSales.requireDeliveryMode(singleCode, GroupSaleApi.PICKUP))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(GrowthError.GRW_GROUP_SALE_EXPRESS_ONLY.code()));

        // 同一个群里其他没截止的群选商品自动接在后面；配送方式比这期少的、没货的不带
        assertThat(buyer("GET", "/group-sales/" + singleCode).body())
                .doesNotContain("\"productId\":\"" + pids.get(0) + "\"");
        version = admin.ok(
                        "PUT",
                        base + "/" + id,
                        "{\"version\":" + version + "," + fields
                                + ",\"cardImageUrl\":\"https://static.example.test/product/2026/12/card.jpg\""
                                + ",\"deliveryModes\":[\"EXPRESS\",\"PICKUP\"]}")
                .get("version")
                .asInt();
        STOCK.put(pids.get(2), BigDecimal.ZERO);
        String more = buyer("GET", "/group-sales/" + singleCode).body();
        assertThat(more)
                .containsOnlyOnce("\"productId\":\"" + pids.get(1) + "\"")
                .contains("\"productId\":\"" + pids.get(0) + "\"")
                .doesNotContain("\"productId\":\"" + pids.get(2) + "\"");
        assertThat(more.indexOf("\"" + pids.get(1) + "\"")).isLessThan(more.indexOf("\"" + pids.get(0) + "\""));

        // 提前结束：页面还能看，不能再下单、不能再改
        admin.ok("POST", base + "/" + id + "/end", "{\"version\":" + version + "}");
        assertThat(buyer("GET", "/group-sales/" + code).body()).contains("\"open\":false");
        assertThat(admin.send("PUT", base + "/" + id, "{\"version\":" + (version + 1) + "," + fields + "}")
                        .body())
                .contains("GRW_GROUP_SALE_ENDED");
    }

    static tools.jackson.databind.JsonNode groupStats(
            AftersaleFlowIntegrationTest.AdminClient admin, String base, String id, int channel) throws Exception {
        return admin.ok("GET", base + "/" + id, null)
                .get("channels")
                .get(channel)
                .get("stats");
    }

    HttpResponse<String> buyer(String method, String path) throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/buyer/v1" + path))
                        .method(method, HttpRequest.BodyPublishers.noBody())
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    /** 小程序不带网页的防跨站令牌；这里先取令牌再提交，等同浏览器。 */
    int postOpen(String code) throws Exception {
        String token = UUID.randomUUID().toString();
        return http.send(
                        HttpRequest.newBuilder(URI.create(
                                        "http://localhost:" + port + "/api/buyer/v1/group-sales/" + code + "/opens"))
                                .header("Cookie", "XSRF-TOKEN=" + token)
                                .header("X-XSRF-TOKEN", token)
                                .POST(HttpRequest.BodyPublishers.noBody())
                                .build(),
                        HttpResponse.BodyHandlers.ofString())
                .statusCode();
    }

    static OrderPaid orderPaid(String orderNo, String parentNo, long itemId, String qty, String amount) {
        Money pay = Money.usd(amount);
        Money zero = Money.usd("0.00");
        return new OrderPaid(
                DomainEvent.newEventId(),
                orderNo,
                Instant.now(),
                parentNo,
                1,
                42L,
                1L,
                FulfillmentType.PHYSICAL,
                "PAY" + orderNo,
                "ch",
                pay,
                Instant.now(),
                List.of(),
                List.of(new OrderLineBrief(
                        orderNo,
                        itemId,
                        "GOODS",
                        null,
                        1L,
                        1L,
                        "Storage box",
                        null,
                        Quantity.of(qty),
                        Money.usd("24.99"),
                        pay,
                        Map.of())),
                pay,
                zero,
                zero,
                zero,
                zero,
                false,
                false,
                false,
                1,
                false,
                null,
                "vsmall.2c");
    }

    static AftersaleRefunded refunded(String orderNo, String parentNo, long itemId, String qty, String amount) {
        Money total = Money.usd(amount);
        Money zero = Money.usd("0.00");
        String no = "AS" + UUID.randomUUID();
        return new AftersaleRefunded(
                DomainEvent.newEventId(),
                no,
                Instant.now(),
                no,
                orderNo,
                parentNo,
                42L,
                1L,
                "R" + no,
                total,
                zero,
                zero,
                List.of(),
                zero,
                zero,
                zero,
                "BUYER",
                true,
                List.of(new RefundedItem(itemId, 1L, 1L, "GOODS", Quantity.of(qty), total, true, List.of())),
                List.of(),
                null,
                null,
                false,
                null,
                false,
                "vsmall.2c");
    }

    // ---------------------------------------------------------------- 工具

    long product() {
        long id = PRODUCTS.incrementAndGet();
        ON_SHELF.put(id, true);
        STOCK.put(id, new BigDecimal("100"));
        return id;
    }

    void flag(boolean on, String... keys) {
        for (String k : keys) {
            jdbc.sql("UPDATE feature_flag SET enabled = ? WHERE flag_key = ?")
                    .params(on ? 1 : 0, k)
                    .update();
        }
        flags.invalidate();
    }

    void publish(DomainEvent e) {
        tx.executeWithoutResult(s -> publisher.publishEvent(e));
    }

    static OfferChanged offerChanged(long productId, OfferChangeType type) {
        return new OfferChanged(
                DomainEvent.newEventId(),
                String.valueOf(offerOf(productId)),
                Instant.now(),
                offerOf(productId),
                productId,
                1,
                type,
                "GOODS",
                FulfillmentType.PHYSICAL,
                false,
                Set.of(),
                1,
                null);
    }

    long account(Platform platform, boolean warmingUp) {
        return accounts.create(new GrowthAccountApi.SaveAccountCommand(
                        platform,
                        "g4_" + platform.utmSource() + "_" + HANDLES.incrementAndGet(),
                        "vsmall",
                        5,
                        "ACTIVE",
                        warmingUp
                                ? Instant.now().plus(Duration.ofDays(20))
                                : Instant.now().minus(Duration.ofDays(1)),
                        OPS))
                .accountId();
    }

    String handleOf(long accountId) {
        return jdbc.sql("SELECT handle FROM grw_account WHERE id = ?")
                .param(accountId)
                .query(String.class)
                .single();
    }

    /** 草稿：每个变体填文案（Pinterest、Instagram 带图）。 */
    PostView draft(long productId, Map<Platform, Long> targets) {
        List<VariantTarget> ts = targets.entrySet().stream()
                .map(e -> new VariantTarget(e.getKey(), e.getValue()))
                .toList();
        PostView p = drafts.createDraft(new CreatePostDraftCommand(
                "g4-" + UUID.randomUUID(),
                "Stay cool this summer",
                null,
                null,
                null,
                List.of(productId),
                ts,
                false,
                PostDraftApi.SOURCE_MANUAL,
                OPS));
        for (VariantView v : p.variants()) {
            boolean needsImage = v.platform() == Platform.PINTEREST || v.platform() == Platform.INSTAGRAM;
            p = posts.editVariant(new EditVariantCommand(
                    p.postId(),
                    v.variantId(),
                    p.version(),
                    v.accountId(),
                    "Bladeless neck fan for hot commutes.",
                    List.of("summer"),
                    needsImage ? List.of(image) : List.of(),
                    null,
                    null,
                    OPS));
        }
        return p;
    }

    PostView approved(long productId, Map<Platform, Long> targets) {
        PostView p = draft(productId, targets);
        p = posts.submitForReview(new SubmitCommand(p.postId(), p.version(), null, OPS));
        return posts.approve(new ReviewCommand(p.postId(), p.version(), "ok", REVIEWER));
    }

    long tasks(long postId, String status) {
        return jdbc.sql("SELECT COUNT(*) FROM grw_publish_task WHERE post_id = ? AND status = ?")
                .params(postId, status)
                .query(Long.class)
                .single();
    }

    /** 等监听器提交（consumed_event 与业务写入同一事务）。 */
    void awaitConsumed(String eventId) {
        await().atMost(Duration.ofSeconds(20))
                .until(() -> jdbc.sql("SELECT COUNT(*) FROM consumed_event WHERE event_id = ? AND consumer = ?")
                                .params(eventId, "growth.offer-availability")
                                .query(Long.class)
                                .single()
                        == 1L);
    }

    LocalDateTime pausedAtOf(long postId) {
        return jdbc.sql("SELECT paused_at FROM grw_post WHERE id = ?")
                .param(postId)
                .query(LocalDateTime.class)
                .single();
    }

    long todo(String type) {
        return todos.stream()
                .filter(t -> t.types().contains(type))
                .findFirst()
                .orElseThrow()
                .countTodo(TodoScope.OPS, null, List.of(type))
                .get(type);
    }

    /** 模拟发布回写（报表按已发布的变体出行）。 */
    void published(long variantId, LocalDateTime at) {
        jdbc.sql("UPDATE grw_post_variant SET publish_status = 'PUBLISHED', published_at = ?,"
                        + " external_url = 'https://example.test/post' WHERE id = ?")
                .params(at, variantId)
                .update();
    }

    void clicks(long shortLinkId, LocalDateTime at, int n) {
        jdbc.sql("INSERT INTO ana_link_click_hourly (short_link_id, hour, device_class, clicks, bot_clicks, updated_at)"
                        + " VALUES (?, ?, 'MOBILE', ?, 1, ?)")
                .params(shortLinkId, at.withMinute(0).withSecond(0).withNano(0), n, at)
                .update();
    }

    /** 一个已支付子单，三种模型都归到该帖子变体（社媒来源）。 */
    void order(String orderNo, LocalDateTime paidAt, String source, String content, String revenue) {
        jdbc.sql(
                        "INSERT INTO ana_order_anon (order_no, parent_order_no, anon_id, user_id, biz_code, first_order, paid_at,"
                                + " created_at) VALUES (?, ?, NULL, ?, 'self.vsmall.2c', 0, ?, ?)")
                .params(orderNo, "P" + orderNo, ids.incrementAndGet(), paidAt, paidAt)
                .update();
        for (String model : List.of("LAST_NON_DIRECT", "FIRST", "LINEAR")) {
            jdbc.sql(
                            "INSERT INTO ana_order_attribution (id, order_no, model, touchpoint_id, source, medium, campaign, content,"
                                    + " weight, revenue, currency, margin, biz_code, paid_at, created_at)"
                                    + " VALUES (?, ?, ?, ?, ?, 'social', 'organic', ?, 1, ?, 'USD', NULL, 'self.vsmall.2c', ?, ?)")
                    .params(
                            ids.incrementAndGet(),
                            orderNo,
                            model,
                            ids.get(),
                            source,
                            content,
                            new BigDecimal(revenue).setScale(2, RoundingMode.DOWN),
                            paidAt,
                            paidAt)
                    .update();
        }
    }

    void metrics(long variantId, LocalDate day, long impressions, long engagements) {
        jdbc.sql("INSERT INTO grw_post_metrics (variant_id, stat_date, provider_code, impressions, engagements,"
                        + " clicks_platform, saves, pulled_at) VALUES (?, ?, 'ayrshare', ?, ?, 0, 0, ?)")
                .params(variantId, day, impressions, engagements, LocalDateTime.now(ZoneOffset.UTC))
                .update();
    }

    /** 自营（sellerId 1）的发码券模板：满 0 减 $3，有效期 14 天。 */
    long template(int perUser) {
        long id = promotion.saveTemplate(new PromotionAdminApi.CouponTemplateUpsertCommand(
                UUID.randomUUID().toString(),
                null,
                1L,
                "G4 channel " + UUID.randomUUID().toString().substring(0, 6),
                CouponType.AMOUNT_OFF,
                CouponPurpose.MARKETING,
                Money.usd("3.00"),
                null,
                null,
                Money.zero(),
                new ScopeRule(null, null, null, null, null, null, null, null, null, false, true),
                new CouponValidity(ValidityType.RELATIVE, null, null, 14),
                null,
                perUser,
                Distribution.CODE,
                null,
                true,
                true,
                Money.usd("500.00"),
                "v1",
                Bearer.PLATFORM,
                1L));
        promotion.changeTemplateStatus(1L, id, TemplateStatus.ACTIVE, 1L);
        return id;
    }
}
