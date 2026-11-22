package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.sun.net.httpserver.HttpServer;
import com.yuanyuan.agent.api.InboxApi;
import com.yuanyuan.agent.api.InboxApi.InboxItemView;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;
import com.yuanyuan.common.Money;
import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.config.application.DbSysConfig;
import com.yuanyuan.inventory.api.StockManageApi;
import com.yuanyuan.inventory.api.WarehouseAdminApi;
import com.yuanyuan.product.api.AttributeType;
import com.yuanyuan.product.api.CatalogAdminApi;
import com.yuanyuan.product.api.InputType;
import com.yuanyuan.product.api.ListingProtocolAdminApi;
import com.yuanyuan.product.api.ReturnPolicy;
import com.yuanyuan.selection.api.SelectionDecisionApi;
import com.yuanyuan.selection.api.SelectionDecisionApi.DecideCommand;
import com.yuanyuan.selection.api.SelectionDecisionApi.DecisionResult;
import com.yuanyuan.selection.api.SelectionDecisionApi.ListingContent;
import com.yuanyuan.selection.api.SelectionDecisionApi.ListingPreview;
import com.yuanyuan.selection.api.SelectionDecisionApi.ListingView;
import com.yuanyuan.selection.api.SelectionDecisionApi.RetryCommand;
import com.yuanyuan.selection.api.SelectionQueryApi;
import com.yuanyuan.selection.application.ListingFlow;
import com.yuanyuan.selection.application.ListingGateways;
import com.yuanyuan.supply.api.SourceCatalogApi;
import com.yuanyuan.supply.api.SourceCatalogApi.ImportSourceProductCommand;
import com.yuanyuan.supply.api.SourceCatalogApi.VariantInput;
import com.yuanyuan.supply.api.SourceQuoteApi;
import com.yuanyuan.supply.api.SupplierAdminApi;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 智能选品一键上架（平台 SPI 计划 X3 验收，设计变更 platform-spi #640–#659），MySQL + Redis + MinIO。供应链、素材库、内容红线、发品协议、价格、
 * 上下架、库存都是真实模块；外部只有三处替身：货源目录（{@code importFromCatalog} 改为用固定的货源数据走真实的 {@code importProduct}，
 * 内存与人工供应商都没有目录端口）、货源只读详情（{@link SourceQuoteApi}）、模型服务（{@link ClaudeApiStub}）。图片来自本机 HTTP 服务。
 * 候选直接写进 sel_topic / sel_candidate / sel_score（流水线由 X2 的测试覆盖）。
 *
 * <ul>
 *   <li>{@code failAtEachStepThenResume}：七步每步各注入一次失败（一轮在调用前抛，一轮在调用成功后、断点落库前抛）后重进 → 最终商品、offer、
 *       绑定、发品提交各 1 行，售价为预览价，已上架；
 *   <li>{@code differentReviewerRequiredForListingProtocol}：开关打开时选品发品创建的产品，提交人本人审核 PRODUCT_SELF_REVIEW，另一人可通过；
 *   <li>{@code validateRejectsLowMargin}：售价改到毛利低于底线 → SEL_MARGIN_BELOW_FLOOR，不生成决定与流程；
 *   <li>{@code perDayLimitEnforced}：当日上架数到上限 → SEL_LISTING_DAILY_LIMIT；
 *   <li>{@code redLineBlocksDraft}：AI 文案含 "Made in USA" → 发品提交一步失败并给出原因；人改文案后重进成功；
 *   <li>{@code watchAndRejectHideCandidate}：观察 / 驳回后候选不在今日推荐，驳回须选原因，驳回后主题 SUPPRESSED。
 *   <li>AGW（动作网关，设计变更 platform-spi #536 起）：「通过并上架」经网关提交 {@code listing.publish}（L1）。{@code list()} 在提交后由另一人在收件箱批准
 *       （测试夹具），其余用例照旧；{@code publishGoesThroughGatewayAtL1}：提交后只有收件箱条目、没有决定与流程，批准后才写决定并跑完七步；
 *       {@code perDayLimitAtApprovalViaGateway}：策略 perDay 到上限时批准被拒（AGT_ACTION_INVALID_INPUT、条目仍待处理），再提交直接 SEL_LISTING_DAILY_LIMIT；
 *       {@code resubmitAfterInboxReject}：收件箱驳回后同样内容重新提交得到新条目；
 *       {@code gatewayDisabledGraysOutListing}：开关 agent.gateway 关闭时工作台标出、提交 AGT_GATEWAY_DISABLED，不绕过网关。
 * </ul>
 */
@SpringBootTest(
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "shop.listing.images.allow-private-hosts=true"
        })
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SelectionListingIntegrationTest {

    static final ClaudeApiStub STUB = new ClaudeApiStub();
    static final GenericContainer<?> MINIO = SharedContainers.minio();
    static HttpServer images;
    static final Map<String, byte[]> IMAGE_BODIES = new ConcurrentHashMap<>();
    static final long OPERATOR = 11L;
    static final long REVIEWER = 12L;

    /** 注入的失败：方法名 → true 调用前抛 / false 调用成功后抛（各一次）。 */
    static final Map<String, Boolean> FAIL = new ConcurrentHashMap<>();

    static {
        MINIO.start();
    }

    @DynamicPropertySource
    static void external(DynamicPropertyRegistry r) {
        r.add("ANTHROPIC_BASE_URL", STUB::baseUrl);
        r.add("ANTHROPIC_API_KEY_REF", () -> "env:X3_TEST_ANTHROPIC_KEY");
        r.add("X3_TEST_ANTHROPIC_KEY", () -> "sk-ant-x3-test-not-a-real-key");
        r.add("ANTHROPIC_TIMEOUT_MS", () -> "5000");
        String endpoint = "http://" + MINIO.getHost() + ":" + MINIO.getMappedPort(9000);
        r.add("shop.storage.s3.endpoint", () -> endpoint);
        r.add("shop.storage.s3.public-endpoint", () -> endpoint);
        r.add("shop.storage.s3.access-key", () -> SharedContainers.MINIO_USER);
        r.add("shop.storage.s3.secret-key", () -> SharedContainers.MINIO_PASSWORD);
        r.add("shop.storage.s3.bucket", () -> "selection-listing-test");
        r.add("shop.storage.s3.auto-create-bucket", () -> "true");
    }

    static String imageUrl(String path) {
        return "http://127.0.0.1:" + images.getAddress().getPort() + path;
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

        /** 货源目录替身：importFromCatalog 用固定货源数据走真实的 importProduct（幂等语义不变），其余转给真实实现。 */
        @Bean
        @Primary
        SourceCatalogApi catalogWithFakePort(ApplicationContext ctx) {
            return (SourceCatalogApi) Proxy.newProxyInstance(
                    SourceCatalogApi.class.getClassLoader(), new Class<?>[] {SourceCatalogApi.class}, (p, m, args) -> {
                        SourceCatalogApi real = real(ctx, SourceCatalogApi.class, p);
                        if (m.getName().equals("importFromCatalog")) {
                            long supplier = (Long) args[0];
                            String ext = (String) args[1];
                            return real.importProduct(new ImportSourceProductCommand(
                                    supplier,
                                    ext,
                                    "Bladeless Portable Neck Fan " + ext,
                                    "C1",
                                    Map.of(),
                                    List.of(new VariantInput(
                                            ext + "-W",
                                            ext + "W",
                                            Map.of("color", "White"),
                                            260,
                                            "200x150x80",
                                            null,
                                            Money.usd("6.00"))),
                                    (Long) args[2],
                                    List.of(imageUrl("/fan/" + ext + "-1.png"), imageUrl("/fan/" + ext + "-2.png"))));
                        }
                        return invoke(real, m, args);
                    });
        }

        @Bean
        @Primary
        SourceQuoteApi fakeQuotes() {
            return new SourceQuoteApi() {
                @Override
                public SourceProductDetail product(long supplierId, String extProductId) {
                    return new SourceProductDetail(
                            supplierId,
                            extProductId,
                            "Bladeless Portable Neck Fan " + extProductId,
                            "C1",
                            List.of(
                                    URI.create(imageUrl("/fan/" + extProductId + "-1.png")),
                                    URI.create(imageUrl("/fan/" + extProductId + "-2.png"))),
                            List.of(new SourceVariantDetail(
                                    extProductId + "-W",
                                    extProductId + "W",
                                    Map.of("color", "White"),
                                    Money.usd("6.00"),
                                    260,
                                    "200x150x80")));
                }

                @Override
                public List<VariantStock> stock(long supplierId, List<String> extVariantIds) {
                    return List.of();
                }

                @Override
                public List<QuoteOption> quote(long supplierId, String extVariantId, QuoteDestination d) {
                    return List.of();
                }
            };
        }

        /** 失败注入：包住真实的 {@link ListingGateways}，按 {@link #FAIL} 在调用前或调用成功后抛一次可重试错误。 */
        @Bean
        @Primary
        ListingGateways failingGateways(ApplicationContext ctx) {
            return (ListingGateways) Proxy.newProxyInstance(
                    ListingGateways.class.getClassLoader(), new Class<?>[] {ListingGateways.class}, (p, m, args) -> {
                        ListingGateways real = real(ctx, ListingGateways.class, p);
                        Boolean before = FAIL.get(m.getName());
                        if (Boolean.TRUE.equals(before) && FAIL.remove(m.getName()) != null) {
                            throw new BizException(INJECTED);
                        }
                        Object out = invoke(real, m, args);
                        if (Boolean.FALSE.equals(before) && FAIL.remove(m.getName()) != null) {
                            throw new BizException(INJECTED);
                        }
                        return out;
                    });
        }

        static <T> T real(ApplicationContext ctx, Class<T> type, Object proxy) {
            return ctx.getBeansOfType(type).values().stream()
                    .filter(b -> b != proxy && !Proxy.isProxyClass(b.getClass()))
                    .findFirst()
                    .orElseThrow();
        }

        static Object invoke(Object target, java.lang.reflect.Method m, Object[] args) throws Throwable {
            try {
                return m.invoke(target, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }
    }

    static final ErrorCode INJECTED = new ErrorCode() {
        @Override
        public String code() {
            return "TEST_INJECTED";
        }

        @Override
        public ErrorCategory category() {
            return ErrorCategory.UNAVAILABLE;
        }

        @Override
        public String defaultMessage() {
            return "injected";
        }
    };

    /** AI 草稿：标题按候选的外部 id 决定是否带红线词。 */
    static String respond(String body) {
        if (!body.contains("You write product listing copy")) {
            return null;
        }
        String title = body.contains("FAN-RED") ? "Neck Fan Made in USA, 3 Speeds" : "Bladeless Neck Fan, 3 Speeds";
        return "{\"title\":\"" + title + "\",\"features\":[\"Bladeless design keeps hair safe\","
                + "\"Three fan speeds\",\"Charges over USB-C\"],\"description\":\"A light neck fan for hot days.\\n\\n"
                + "It rests on the shoulders and charges over USB-C.\",\"attributes\":[{\"code\":\"color\",\"value\":\"White\"}]}";
    }

    @Autowired
    SelectionDecisionApi decisions;

    @Autowired
    SelectionQueryApi query;

    @Autowired
    ListingFlow flow;

    @Autowired
    CatalogAdminApi catalog;

    @Autowired
    ListingProtocolAdminApi listingAdmin;

    @Autowired
    StockManageApi stock;

    @Autowired
    WarehouseAdminApi warehouses;

    @Autowired
    SupplierAdminApi suppliers;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    InboxApi inbox;

    @Autowired
    DbFeatureFlags flags;

    @Autowired
    DbSysConfig sysConfig;

    final String tag = UUID.randomUUID().toString().substring(0, 6);
    final AtomicLong seq = new AtomicLong(7_100_000_000L + System.nanoTime() % 1_000_000L * 1000);
    long category;
    long warehouse;
    long supplier;
    long topic;

    @BeforeAll
    void setUp() throws Exception {
        startImages();
        for (String f : List.of(
                "selection.enabled",
                "selection.listing",
                "agent.ai",
                "agent.assets",
                "agent.content-guard",
                "supply.enabled",
                "inventory.supplier-warehouse",
                "agent.gateway")) {
            jdbc.sql("UPDATE feature_flag SET enabled = 1 WHERE flag_key = ?")
                    .param(f)
                    .update();
        }
        flags.invalidate();
        perDay(100);
        STUB.mode(ClaudeApiStub.Mode.OK);
        STUB.responder(SelectionListingIntegrationTest::respond);

        long color = catalog.saveAttribute(new CatalogAdminApi.SaveAttributeCommand(
                null, "color", "Color", AttributeType.NORMAL, InputType.SINGLE, null, List.of("White", "Black")));
        long root = catalog.saveCategory(new CatalogAdminApi.SaveCategoryCommand(
                null, 0, "Home " + tag, 1, null, null, null, List.of(), null, null));
        category = catalog.saveCategory(new CatalogAdminApi.SaveCategoryCommand(
                null,
                root,
                "Fans " + tag,
                1,
                "txcd_99999999",
                new ReturnPolicy(true, 30, false, "2026-11"),
                2,
                List.of("BATTERIES"),
                null,
                null));
        catalog.saveCategoryTemplate(category, List.of(new CatalogAdminApi.CategoryAttrItem(color, false, true, 1)));
        warehouse = warehouses.createWarehouse(new WarehouseAdminApi.SaveWarehouseCommand(
                1L,
                "SEL" + tag,
                "Selection IT " + tag,
                "SUPPLIER",
                "PLATFORM",
                new WarehouseAdminApi.AddressDto("1 Supplier Way", "", "Ontario", "CA", "91761", "US"),
                "America/Los_Angeles",
                LocalTime.NOON,
                2,
                Set.of(),
                500,
                false,
                1L));
        supplier = suppliers.createSupplier(new SupplierAdminApi.SaveSupplierCommand(
                "SEL" + tag,
                "Selection supplier " + tag,
                "manual",
                Set.of("DROPSHIP_TO_CONSUMER"),
                "OFFLINE",
                "US",
                warehouse,
                3,
                null,
                1L));
        topic = seq.incrementAndGet();
        jdbc.sql("""
                        INSERT INTO sel_topic (id, name, display_name, platform_category_id, search_terms, sample_desc, first_seen,
                                               last_seen, status, version, created_at, updated_at)
                        VALUES (?, ?, 'Neck fan', ?, '["neck fan"]', '', ?, ?, 'ACTIVE', 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))""")
                .params(topic, "neck fan " + tag, category, today(), today())
                .update();
    }

    @AfterAll
    void stop() {
        STUB.close();
        images.stop(0);
    }

    static void startImages() throws Exception {
        if (images != null) {
            return;
        }
        images = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        images.createContext("/", ex -> {
            byte[] b = IMAGE_BODIES.computeIfAbsent(ex.getRequestURI().getPath(), k -> png());
            ex.getResponseHeaders().add("Content-Type", "image/png");
            ex.sendResponseHeaders(200, b.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(b);
            }
            ex.close();
        });
        images.start();
    }

    static byte[] png() {
        try {
            BufferedImage img = new BufferedImage(1200, 1200, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = img.createGraphics();
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, 1200, 1200);
            g.setColor(Color.DARK_GRAY);
            g.fillRect(400, 400, 400, 400);
            g.dispose();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(img, "png", out);
            return out.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    LocalDate today() {
        return decisions.today();
    }

    void config(String key, String value) {
        jdbc.sql("UPDATE sys_config SET config_value = ? WHERE config_key = ?")
                .params(value, key)
                .update();
        sysConfig.invalidate();
    }

    /** 动作 listing.publish 在 self.vsmall.2c 上的每日上限（AGW：原 sys_config selection.listing.per-day）。 */
    void perDay(int n) {
        jdbc.sql("UPDATE agt_action_policy SET limits = JSON_OBJECT('perDay', ?, 'maxStockCap', 50)"
                        + " WHERE action_code = 'listing.publish' AND biz_code = 'self.vsmall.2c'")
                .param(n)
                .update();
    }

    /** 一个通过硬过滤、排第 rank 的候选（货源 6.00 + 运费 3.00，建议价 24.99）。 */
    long candidate(String ext, int rank) {
        long id = seq.incrementAndGet();
        jdbc.sql("""
                        INSERT INTO sel_candidate (id, topic_id, supplier_id, ext_product_id, ext_variant_id, title, image_url, match_rank,
                                                   currency, source_cost, shipping_cost, landed_cost, floor_price, suggested_price,
                                                   margin_amount, margin_rate, cost_detail, filter_result, status, last_biz_date, version,
                                                   created_at, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, 1, 'USD', 6.00, 3.00, 14.27, 19.99, 24.99, 10.72, 0.4290,
                                '{"shippingMaxDays":6}', '{"passed":true,"hits":[],"notes":[]}', 'PASSED', ?, 0,
                                UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))""")
                .params(
                        id,
                        topic,
                        supplier,
                        ext,
                        ext + "-W",
                        "Bladeless Portable Neck Fan " + ext,
                        imageUrl("/fan/" + ext + "-1.png"),
                        today())
                .update();
        jdbc.sql("""
                        INSERT INTO sel_score (id, candidate_id, biz_date, score_version, total, weighted, confidence, source_count,
                                               dimensions, rank_no, report_status, scored_at)
                        VALUES (?, ?, ?, 'sv-test', 80, 80, 1.00, 3, '[]', ?, 'NOT_REQUESTED', UTC_TIMESTAMP(3))""").params(seq.incrementAndGet(), id, today(), rank).update();
        return id;
    }

    /** 生成草稿后按预览内容「通过并上架」。 */
    DecisionResult list(long candidateId, Money price) {
        ListingPreview p = decisions.generateDraft(candidateId, OPERATOR);
        ListingContent c = p.content();
        ListingContent confirmed = new ListingContent(
                c.title(),
                c.features(),
                c.description(),
                c.imageUrls(),
                c.categoryId(),
                c.brand(),
                c.attributes(),
                true);
        DecisionResult submitted = decisions.decide(
                new DecideCommand(candidateId, SelectionDecisionApi.LIST, null, null, confirmed, price, 40, OPERATOR));
        // AGW：提交进了「待我处理」，由另一人批准后才生效（批准同步跑到第一个等待或失败的步骤）
        inbox.approve(submitted.submission().inboxItemId(), REVIEWER);
        SelectionDecisionApi.CandidateWorkspace w =
                decisions.workspace(candidateId).orElseThrow();
        return new DecisionResult(w.lastDecision(), w.listing());
    }

    /** 生成草稿后只提交「通过并上架」（不批准）。 */
    DecisionResult submitList(long candidateId) {
        ListingContent c = decisions.generateDraft(candidateId, OPERATOR).content();
        ListingContent confirmed = new ListingContent(
                c.title(),
                c.features(),
                c.description(),
                c.imageUrls(),
                c.categoryId(),
                c.brand(),
                c.attributes(),
                true);
        return decisions.decide(new DecideCommand(
                candidateId, SelectionDecisionApi.LIST, null, null, confirmed, Money.usd("24.99"), 40, OPERATOR));
    }

    ListingView view(long decisionId) {
        return decisions.listing(decisionId).orElseThrow();
    }

    /** 审核人在现有审核页通过（新产品经产品提交审核）。 */
    void approve(long decisionId, long reviewer) {
        String no = view(decisionId).submissionNo();
        Long productSubmission = listingAdmin.get(no).productSubmissionId();
        catalog.reviewSubmission(
                new CatalogAdminApi.ReviewSubmissionCommand(productSubmission, true, null, null, reviewer));
        await().atMost(Duration.ofSeconds(20))
                .until(() -> jdbc.sql("SELECT status FROM listing_submission WHERE submission_no = ?")
                        .param(no)
                        .query(String.class)
                        .single()
                        .equals("APPROVED"));
    }

    /** 模拟供应链库存同步写入虚拟仓（绑定后的下一次同步）。 */
    void syncStock(long decisionId) {
        ListingView v = view(decisionId);
        stock.syncSupplierAvailable(new StockManageApi.SyncSupplierStockCommand(
                1L,
                warehouse,
                v.offerId(),
                v.productId(),
                new BigDecimal("500"),
                new BigDecimal("40"),
                Instant.now(),
                "sel-it-" + v.offerId()));
    }

    /** 可重试的失败（如素材登记与入库事件的并发登记撞锁）先重进，直到停在等待、业务失败或结束。 */
    ListingView settle(long decisionId) {
        ListingView v = view(decisionId);
        for (int i = 0; i < 3 && v.status().equals("FAILED"); i++) {
            boolean retryable =
                    v.steps().stream().anyMatch(s -> s.status().equals("FAILED") && "RETRYABLE".equals(s.errorKind()));
            if (!retryable) {
                break;
            }
            v = decisions.retry(new RetryCommand(decisionId, null, OPERATOR));
        }
        return v;
    }

    /** 重进直到结束或卡在需要人处理的步骤（发品审核、库存同步由测试推进）。 */
    ListingView drive(long decisionId) {
        for (int i = 0; i < 30; i++) {
            ListingView v = view(decisionId);
            if (v.status().equals("LISTED") || v.status().equals("ABORTED")) {
                return v;
            }
            String waiting = v.steps().stream()
                    .filter(s -> s.status().equals("WAITING"))
                    .map(SelectionDecisionApi.FlowStepView::waitingFor)
                    .findFirst()
                    .orElse(null);
            if ("REVIEW".equals(waiting)) {
                approve(decisionId, REVIEWER);
            } else if ("STOCK".equals(waiting)) {
                syncStock(decisionId);
            }
            flow.resume(decisionId, true);
        }
        return view(decisionId);
    }

    void assertSingleProduct(long decisionId) {
        ListingView v = view(decisionId);
        assertThat(v.status()).as(v.lastError()).isEqualTo("LISTED");
        String ref = "SEL-" + decisionId;
        assertThat(count("SELECT COUNT(*) FROM listing_submission WHERE external_ref = ?", ref))
                .as("发品提交")
                .isEqualTo(1);
        assertThat(count(
                        "SELECT COUNT(*) FROM listing_submission_offer o JOIN listing_submission s"
                                + " ON s.submission_no = o.submission_no WHERE s.external_ref = ?",
                        ref))
                .as("offer")
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM offer WHERE id = ?", v.offerId()))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM product WHERE id = ?", v.productId()))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM supply_sku_binding WHERE offer_id = ?", v.offerId()))
                .as("绑定")
                .isEqualTo(1);
        assertThat(jdbc.sql("SELECT status FROM offer WHERE id = ?")
                        .param(v.offerId())
                        .query(String.class)
                        .single())
                .isEqualTo("ON_SHELF");
        assertThat(jdbc.sql(
                                "SELECT amount FROM offer_price WHERE offer_id = ? AND price_type = 'REGULAR' ORDER BY id DESC LIMIT 1")
                        .param(v.offerId())
                        .query(BigDecimal.class)
                        .single())
                .isEqualByComparingTo("24.99");
        assertThat(jdbc.sql("SELECT warehouse_id FROM supply_sku_binding WHERE offer_id = ?")
                        .param(v.offerId())
                        .query(Long.class)
                        .single())
                .isEqualTo(warehouse);
        assertThat(jdbc.sql("SELECT client_type FROM listing_submission WHERE external_ref = ?")
                        .param(ref)
                        .query(String.class)
                        .single())
                .isEqualTo("SELECTION");
    }

    long count(String sql, Object param) {
        return jdbc.sql(sql).param(param).query(Long.class).single();
    }

    static final List<String> STEP_METHODS =
            List.of("importSource", "registerAsset", "submit", "submission", "bind", "changePrice", "onShelf");

    @Test
    void failAtEachStepThenResume() {
        for (boolean before : List.of(true, false)) {
            long c = candidate((before ? "FAN-B" : "FAN-A") + tag, 1);
            STEP_METHODS.forEach(m -> FAIL.put(m, before));
            DecisionResult r = list(c, Money.usd("24.99"));
            long id = r.decision().decisionId();
            assertThat(r.listing().status()).as(r.listing().lastError()).isEqualTo("FAILED");
            List<String> failedSteps = new ArrayList<>();
            ListingView v = drive(id);
            for (int i = 0; i < 30 && !v.status().equals("LISTED"); i++) {
                v.steps().stream().filter(s -> s.status().equals("FAILED")).forEach(s -> failedSteps.add(s.step()));
                v = drive(id);
            }
            assertThat(FAIL).as("每个注入点都触发过 " + v.lastError()).isEmpty();
            assertThat(v.steps()).allSatisfy(s -> {
                assertThat(s.status()).isEqualTo("SUCCEEDED");
                assertThat(s.attempt()).as(s.step()).isGreaterThanOrEqualTo(2);
            });
            assertSingleProduct(id);
            assertThat(query.today()).noneMatch(x -> x.candidateId() == c);
        }
    }

    @Test
    void differentReviewerRequiredForListingProtocol() {
        config("product.review.require-different-reviewer", "true");
        try {
            long c = candidate("FAN-R" + tag, 2);
            long id = list(c, Money.usd("24.99")).decision().decisionId();
            settle(id);
            assertThat(view(id).steps().stream()
                            .filter(s -> s.step().equals("REVIEW"))
                            .findFirst()
                            .orElseThrow()
                            .waitingFor())
                    .isEqualTo("REVIEW");
            Long productSubmission = listingAdmin.get(view(id).submissionNo()).productSubmissionId();
            assertThat(jdbc.sql("SELECT submitted_by FROM product_submission WHERE id = ?")
                            .param(productSubmission)
                            .query(Long.class)
                            .single())
                    .isEqualTo(OPERATOR);
            assertThatThrownBy(() -> catalog.reviewSubmission(
                            new CatalogAdminApi.ReviewSubmissionCommand(productSubmission, true, null, null, OPERATOR)))
                    .isInstanceOf(BizException.class)
                    .hasFieldOrPropertyWithValue("code", "PRODUCT_SELF_REVIEW");
            ListingView v = drive(id);
            assertThat(v.status()).isEqualTo("LISTED");
        } finally {
            config("product.review.require-different-reviewer", "false");
        }
    }

    @Test
    void validateRejectsLowMargin() {
        long c = candidate("FAN-L" + tag, 3);
        int before = (int) count("SELECT COUNT(*) FROM sel_decision WHERE candidate_id = ?", c);
        assertThatThrownBy(() -> list(c, Money.usd("12.99")))
                .isInstanceOf(BizException.class)
                .hasFieldOrPropertyWithValue("code", "SEL_MARGIN_BELOW_FLOOR");
        assertThat(count("SELECT COUNT(*) FROM sel_decision WHERE candidate_id = ?", c))
                .isEqualTo(before);
        assertThat(count("SELECT COUNT(*) FROM sel_listing WHERE candidate_id = ?", c))
                .isZero();
        assertThat(decisions.priceCheck(c, Money.usd("12.99")).meetsFloor()).isFalse();
        assertThat(decisions.priceCheck(c, Money.usd("24.99")).marginRate()).isEqualByComparingTo("0.4290");
    }

    @Test
    void perDayLimitEnforced() {
        int listed = (int) count(
                "SELECT COUNT(*) FROM sel_decision d JOIN sel_listing l ON l.decision_id = d.id WHERE d.biz_date = ?"
                        + " AND l.status <> 'ABORTED'",
                today());
        perDay(listed);
        try {
            long c = candidate("FAN-D" + tag, 4);
            assertThatThrownBy(() -> list(c, Money.usd("24.99")))
                    .isInstanceOf(BizException.class)
                    .hasFieldOrPropertyWithValue("code", "SEL_LISTING_DAILY_LIMIT");
            assertThat(count("SELECT COUNT(*) FROM sel_listing WHERE candidate_id = ?", c))
                    .isZero();
        } finally {
            perDay(100);
        }
    }

    @Test
    void publishGoesThroughGatewayAtL1() {
        long c = candidate("FAN-G" + tag, 6);
        DecisionResult r = submitList(c);
        assertThat(r.decision()).isNull();
        assertThat(r.listing()).isNull();
        assertThat(r.submission().status()).isEqualTo("PENDING");
        long itemId = r.submission().inboxItemId();
        InboxItemView item = inbox.get(itemId);
        assertThat(item.actionCode()).isEqualTo("listing.publish");
        assertThat(item.type()).isEqualTo("PREPARED");
        assertThat(item.status()).isEqualTo("PENDING");
        assertThat(item.level().name()).isEqualTo("L1");
        assertThat(item.target()).isEqualTo("candidate:" + c);
        assertThat(item.source()).isEqualTo("USER:" + OPERATOR);
        // 批准前：没有决定、没有上架实例，候选不能再决定（重复点击不会再提交一条）
        assertThat(count("SELECT COUNT(*) FROM sel_decision WHERE candidate_id = ?", c))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM sel_listing WHERE candidate_id = ?", c))
                .isZero();
        SelectionDecisionApi.CandidateWorkspace w = decisions.workspace(c).orElseThrow();
        assertThat(w.gatewayEnabled()).isTrue();
        assertThat(w.pendingInboxItemId()).isEqualTo(itemId);
        assertThat(w.decidable()).isFalse();
        assertThatThrownBy(() -> submitList(c))
                .isInstanceOf(BizException.class)
                .hasFieldOrPropertyWithValue("code", "SEL_ALREADY_DECIDED");

        InboxItemView approved = inbox.approve(itemId, REVIEWER);
        assertThat(approved.status()).isEqualTo("APPROVED");
        assertThat(approved.executedBy()).isEqualTo(REVIEWER);
        SelectionDecisionApi.CandidateWorkspace after = decisions.workspace(c).orElseThrow();
        assertThat(after.pendingInboxItemId()).isNull();
        assertThat(after.lastDecision().decision()).isEqualTo("LIST");
        assertThat(after.lastDecision().decidedBy()).as("决定人 = 提交人").isEqualTo(OPERATOR);
        long id = after.lastDecision().decisionId();
        ListingView v = drive(id);
        assertThat(v.status()).as(v.lastError()).isEqualTo("LISTED");
        assertSingleProduct(id);
        assertThatThrownBy(() -> inbox.approve(itemId, REVIEWER))
                .isInstanceOf(BizException.class)
                .hasFieldOrPropertyWithValue("code", "AGT_INBOX_ALREADY_DECIDED");
    }

    @Test
    void perDayLimitAtApprovalViaGateway() {
        int listed = (int) count(
                "SELECT COUNT(*) FROM sel_decision d JOIN sel_listing l ON l.decision_id = d.id WHERE d.biz_date = ?"
                        + " AND l.status <> 'ABORTED'",
                today());
        perDay(listed + 1);
        try {
            long a = candidate("FAN-PA" + tag, 7);
            long b = candidate("FAN-PB" + tag, 8);
            // 两条都在上限内提交（L1 不占网关计数），进收件箱
            long first = submitList(a).submission().inboxItemId();
            long second = submitList(b).submission().inboxItemId();
            inbox.approve(first, REVIEWER);
            // 批准时再校验：当日已到策略 perDay → 不执行，条目仍待处理
            assertThatThrownBy(() -> inbox.approve(second, REVIEWER))
                    .isInstanceOf(BizException.class)
                    .hasFieldOrPropertyWithValue("code", "AGT_ACTION_INVALID_INPUT");
            assertThat(inbox.get(second).status()).isEqualTo("PENDING");
            assertThat(count("SELECT COUNT(*) FROM sel_listing WHERE candidate_id = ?", b))
                    .isZero();
            // 到上限后再提交：决策接口先跑护栏，直接拒绝、不进收件箱
            long c = candidate("FAN-PC" + tag, 9);
            assertThatThrownBy(() -> submitList(c))
                    .isInstanceOf(BizException.class)
                    .hasFieldOrPropertyWithValue("code", "SEL_LISTING_DAILY_LIMIT");
            assertThat(inbox.pending("listing.publish", "candidate:" + c)).isEmpty();
            inbox.reject(second, com.yuanyuan.agent.api.RejectReason.NOT_NOW, null, REVIEWER);
        } finally {
            perDay(100);
        }
    }

    @Test
    void resubmitAfterInboxReject() {
        long c = candidate("FAN-RJ" + tag, 11);
        long first = submitList(c).submission().inboxItemId();
        inbox.reject(first, com.yuanyuan.agent.api.RejectReason.NOT_NOW, null, REVIEWER);
        assertThat(decisions.workspace(c).orElseThrow().decidable()).isTrue();
        // 同样内容再提交：是新的一次（不拿回已驳回的旧结果）
        DecisionResult again = submitList(c);
        assertThat(again.submission().status()).isEqualTo("PENDING");
        assertThat(again.submission().inboxItemId()).isNotEqualTo(first);
        inbox.reject(again.submission().inboxItemId(), com.yuanyuan.agent.api.RejectReason.NOT_NOW, null, REVIEWER);
    }

    @Test
    void gatewayDisabledGraysOutListing() {
        long c = candidate("FAN-OFF" + tag, 10);
        jdbc.sql("UPDATE feature_flag SET enabled = 0 WHERE flag_key = 'agent.gateway'")
                .update();
        flags.invalidate();
        try {
            assertThat(decisions.workspace(c).orElseThrow().gatewayEnabled()).isFalse();
            assertThatThrownBy(() -> submitList(c))
                    .isInstanceOf(BizException.class)
                    .hasFieldOrPropertyWithValue("code", "AGT_GATEWAY_DISABLED");
            assertThat(count("SELECT COUNT(*) FROM sel_decision WHERE candidate_id = ?", c))
                    .isZero();
        } finally {
            jdbc.sql("UPDATE feature_flag SET enabled = 1 WHERE flag_key = 'agent.gateway'")
                    .update();
            flags.invalidate();
        }
    }

    @Test
    void redLineBlocksDraft() {
        long c = candidate("FAN-RED" + tag, 5);
        long id = list(c, Money.usd("24.99")).decision().decisionId();
        ListingView v = settle(id);
        assertThat(v.status()).isEqualTo("FAILED");
        assertThat(v.currentStep()).isEqualTo("LISTING_SUBMIT");
        assertThat(v.lastError()).contains("SEL_LISTING_CONTENT_BLOCKED").contains("ORIGIN_CLAIM");
        assertThat(v.nextRetryAt()).as("业务错误不自动重试").isNull();
        assertThat(count("SELECT COUNT(*) FROM listing_submission WHERE external_ref = ?", "SEL-" + id))
                .isZero();

        ListingContent old = decisions.workspace(c).orElseThrow().preview().content();
        ListingContent edited = new ListingContent(
                "Bladeless Neck Fan, 3 Speeds",
                old.features(),
                old.description(),
                old.imageUrls(),
                old.categoryId(),
                old.brand(),
                old.attributes(),
                true);
        decisions.retry(new RetryCommand(id, edited, OPERATOR));
        ListingView done = drive(id);
        assertThat(done.status()).as(done.lastError()).isEqualTo("LISTED");
        assertSingleProduct(id);
    }

    @Test
    void watchAndRejectHideCandidate() {
        long w = candidate("FAN-W" + tag, 6);
        long r = candidate("FAN-X" + tag, 7);
        assertThat(query.today()).anyMatch(x -> x.candidateId() == w).anyMatch(x -> x.candidateId() == r);
        decisions.decide(new DecideCommand(w, SelectionDecisionApi.WATCH, null, null, null, null, null, OPERATOR));
        assertThatThrownBy(() -> decisions.decide(
                        new DecideCommand(r, SelectionDecisionApi.REJECT, null, null, null, null, null, OPERATOR)))
                .hasFieldOrPropertyWithValue("code", "SEL_REJECT_REASON_REQUIRED");
        assertThatThrownBy(() -> decisions.decide(
                        new DecideCommand(r, SelectionDecisionApi.REJECT, "OTHER", " ", null, null, null, OPERATOR)))
                .hasFieldOrPropertyWithValue("code", "SEL_REJECT_REASON_REQUIRED");
        decisions.decide(
                new DecideCommand(r, SelectionDecisionApi.REJECT, "LOW_MARGIN", null, null, null, null, OPERATOR));
        assertThat(query.today()).noneMatch(x -> x.candidateId() == w).noneMatch(x -> x.candidateId() == r);
        assertThat(decisions.workspace(w).orElseThrow().lastDecision().watchUntil())
                .isEqualTo(today().plusDays(7));
        assertThat(decisions.workspace(w).orElseThrow().decidable()).isFalse();
        assertThatThrownBy(() -> decisions.decide(
                        new DecideCommand(w, SelectionDecisionApi.WATCH, null, null, null, null, null, OPERATOR)))
                .hasFieldOrPropertyWithValue("code", "SEL_ALREADY_DECIDED");
        assertThat(jdbc.sql("SELECT status FROM sel_topic WHERE id = ?")
                        .param(topic)
                        .query(String.class)
                        .single())
                .isEqualTo("SUPPRESSED");
        // 主题被驳回不影响已有候选的后续测试：恢复
        jdbc.sql("UPDATE sel_topic SET status = 'ACTIVE', suppressed_until = NULL WHERE id = ?")
                .param(topic)
                .update();
    }
}
