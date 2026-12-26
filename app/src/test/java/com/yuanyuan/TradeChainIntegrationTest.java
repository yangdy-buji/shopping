package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.MessageDispatcher;
import com.yuanyuan.channel.tax.api.TaxProvider;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.config.application.DbSysConfig;
import com.yuanyuan.events.payment.PaySucceeded;
import com.yuanyuan.events.trade.OrderClosed;
import com.yuanyuan.events.trade.OrderCreated;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.product.api.PriceQueryApi;
import com.yuanyuan.promotion.api.PromotionCalcApi;
import com.yuanyuan.settlement.api.LedgerQueryApi;
import com.yuanyuan.trade.application.limit.CounterReconciler;
import com.yuanyuan.trade.application.tax.TaxRecalcService;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 迭代 2 退出标准全链路（不用任何替身）：MySQL + Redis + stripe-mock v0.206.0 + Mailpit（SMTP 收件箱）容器，全部经真实 HTTP。
 *
 * <ol>
 *   <li>管理后台：建两个不同州的仓（NJ、TX）→ 类目 / 品牌 / 款 / 两个产品 → offer → 内容审核 → 设价 → A 只入 NJ 仓、B 只入 TX 仓（一张订单必须拆仓）
 *       → 自动上架；平台配送默认运费模板改为固定运费
 *   <li>买家：OTP 登录（验证码从 Mailpit 读取）→ 加购 A、B → 去结算（真实计价：取价、选仓预演、运费、科罗拉多州基础税率降级计税、零售配送费、分摊）
 *       → 提交（多仓拆两张子单、两仓分别预占）→ 支付经 stripe-mock 创建 / 确认 → 用 webhook 密钥自签 payment_intent.succeeded 投递到 /webhooks/stripe
 *   <li>结果：父单已支付、两张子单待发货、两仓库存扣减、OrderPaid ×2、订单确认邮件（Mailpit）一封；账本按父单 / 子单借贷平衡，合同负债 = 子单商品与运费净额，
 *       应交销售税 = 子单税额 + 州规定费用（逐笔一致），降级估算的子单不提交税务
 *   <li>另一张订单不支付：付款时限经 sys_config 调短（可热调参数，设计允许）→ 真实的付款超时关单任务 → 两仓库存释放、OrderClosed、待付款配额回减
 * </ol>
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class TradeChainIntegrationTest {

    static final String WEBHOOK_SECRET = "whsec_test_local_only";
    static final String BUYER_EMAIL = "chain.buyer@example.test";

    @SuppressWarnings("resource")
    static final GenericContainer<?> STRIPE_MOCK = SharedContainers.stripeMock();

    @SuppressWarnings("resource")
    static final GenericContainer<?> MAILPIT = SharedContainers.mailpit();

    /** PayPal 本地模拟服务（迭代 5 切片 5E）：从 deploy/docker/paypal-mock 构建，不连真实 PayPal。 */
    @SuppressWarnings("resource")
    static final GenericContainer<?> PAYPAL_MOCK = new GenericContainer<>(
                    new org.testcontainers.images.builder.ImageFromDockerfile("shop-paypal-mock-chain", false)
                            .withFileFromPath(
                                    ".",
                                    java.nio.file.Path.of("../deploy/docker/paypal-mock")
                                            .toAbsolutePath()))
            .withEnv("PAYPAL_MOCK_CLIENT_ID", "chain-client")
            .withEnv("PAYPAL_MOCK_CLIENT_SECRET", "chain-secret")
            .withEnv("PAYPAL_MOCK_WEBHOOK_ID", "WH-CHAIN")
            .withExposedPorts(12113)
            .waitingFor(Wait.forHttp("/_mock/health").forPort(12113));

    static String paypalBase() {
        return "http://" + PAYPAL_MOCK.getHost() + ":" + PAYPAL_MOCK.getMappedPort(12113);
    }

    @DynamicPropertySource
    static void externals(DynamicPropertyRegistry r) {
        STRIPE_MOCK.start();
        MAILPIT.start();
        PAYPAL_MOCK.start();
        r.add("shop.channel.paypal.base-url", TradeChainIntegrationTest::paypalBase);
        r.add("shop.channel.paypal.client-id", () -> "chain-client");
        r.add("shop.channel.paypal.client-secret", () -> "chain-secret");
        r.add("shop.channel.paypal.webhook-id", () -> "WH-CHAIN");
        r.add(
                "shop.channel.stripe.base-url",
                () -> "http://" + STRIPE_MOCK.getHost() + ":" + STRIPE_MOCK.getMappedPort(12111));
        r.add("shop.channel.stripe.api-key", () -> "sk_test_123");
        r.add("spring.mail.host", MAILPIT::getHost);
        r.add("spring.mail.port", () -> MAILPIT.getMappedPort(1025));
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
        ChainEvents chainEvents() {
            return new ChainEvents();
        }
    }

    /** 只记录事件（发布时同步收到），不替代任何实现。 */
    static class ChainEvents {
        final List<DomainEvent> received = new CopyOnWriteArrayList<>();

        @RecordedAfterCommit
        public void on(OrderCreated e) {
            received.add(e);
        }

        @RecordedAfterCommit
        public void on(OrderPaid e) {
            received.add(e);
        }

        @RecordedAfterCommit
        public void on(OrderClosed e) {
            received.add(e);
        }

        @RecordedAfterCommit
        public void on(PaySucceeded e) {
            received.add(e);
        }

        <T> List<T> of(Class<T> type) {
            return received.stream().filter(type::isInstance).map(type::cast).toList();
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    ApplicationContext ctx;

    @Autowired
    ChainEvents events;

    @Autowired
    DbSysConfig sysConfig;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    TaxRecalcService taxRecalc;

    @Autowired
    CounterReconciler reconciler;

    final JsonMapper json = JsonMapper.builder().build();
    final String tag = UUID.randomUUID().toString().substring(0, 6);
    Browser admin;
    Browser buyer;
    String buyerId;

    @Autowired
    com.yuanyuan.trade.api.TradeInternalApi tradeInternal;

    @Autowired
    com.yuanyuan.trade.api.OrderBizCodeQueryApi orderBizCodes;

    String addressId;
    long nj;
    long tx;
    String offerA;
    String offerB;
    String paidParent;
    List<String> paidOrders;
    /** Order 7 建的带买家参数（plat.packing_slip）的商品，Order 8 复用。 */
    String lampOffer;

    // ---------------------------------------------------------------- 0. 没有替身

    @Test
    @Order(0)
    void everyCollaboratorIsTheRealImplementation() {
        Map<Class<?>, String> expected = new HashMap<>();
        expected.put(PaymentApi.class, "com.yuanyuan.payment.");
        expected.put(TaxProvider.class, "com.yuanyuan.channel.tax.");
        expected.put(FulfillmentApi.class, "com.yuanyuan.fulfillment.");
        expected.put(StockApi.class, "com.yuanyuan.inventory.");
        expected.put(OfferInternalApi.class, "com.yuanyuan.product.");
        expected.put(PriceQueryApi.class, "com.yuanyuan.product.");
        expected.put(PromotionCalcApi.class, "com.yuanyuan.promotion.");
        expected.put(LedgerQueryApi.class, "com.yuanyuan.settlement.");
        expected.put(MessageDispatcher.class, "com.yuanyuan.channel.messaging.");
        expected.forEach((api, pkg) -> {
            Map<String, ?> beans = ctx.getBeansOfType(api);
            assertThat(beans).as(api.getSimpleName()).hasSize(1);
            Class<?> impl = AopUtils.getTargetClass(beans.values().iterator().next());
            assertThat(impl.getName())
                    .as(api.getSimpleName())
                    .startsWith(pkg)
                    .doesNotContain("Stub", "Pending", "Test");
        });
        // 邮件渠道路由到真实的 SMTP 供应商（消息渠道 SPI，变更 iteration-4 #220）
        assertThat(ctx.getBean(MessageDispatcher.class).routeOf(MessageChannel.EMAIL))
                .contains("smtp");
    }

    // ---------------------------------------------------------------- 1. 后台准备：两仓、商品、价格、库存、运费模板

    @Test
    @Order(1)
    void adminSetsUpTwoWarehousesProductsPricesStockAndFreight() throws Exception {
        admin = new Browser();
        adminLogin(admin);
        nj = createWarehouse("NJ" + tag, "Edison NJ " + tag, "NJ", "Edison", "08817", "America/New_York");
        tx = createWarehouse("TX" + tag, "Dallas TX " + tag, "TX", "Dallas", "75201", "America/Chicago");

        String root = adminOk("POST", "/api/admin/v1/catalog/categories", Map.of("name", "Home " + tag))
                .get("id")
                .asString();
        String leaf = adminOk(
                        "POST",
                        "/api/admin/v1/catalog/categories",
                        Map.of("parentId", root, "name", "Air Care " + tag, "taxCode", "txcd_99999999"))
                .get("id")
                .asString();
        String brand = adminOk("POST", "/api/admin/v1/catalog/brands", Map.of("name", "Chainair " + tag))
                .get("id")
                .asString();
        offerA = offer(family(leaf, brand, "Purifier"), "PUR", "Chainair Purifier " + tag, 10);
        offerB = offer(family(leaf, brand, "Filter"), "FLT", "Chainair HEPA Filter " + tag, 2);
        adminOk("POST", "/api/admin/v1/prices/changes", priceChange(offerA, "129.00"));
        adminOk("POST", "/api/admin/v1/prices/changes", priceChange(offerB, "19.99"));
        // A 只在 NJ 仓、B 只在 TX 仓：同时买 A 与 B 必须拆成两张子单（默认仓 OAK1 只有 OfferChanged 建的 0 库存行）
        inbound(nj, offerA, 50);
        inbound(tx, offerB, 50);
        for (String o : List.of(offerA, offerB)) {
            await().atMost(Duration.ofSeconds(20))
                    .untilAsserted(() -> assertThat(adminOk("GET", "/api/admin/v1/offers/" + o, null)
                                    .get("status")
                                    .asString())
                            .isEqualTo("ON_SHELF"));
        }

        // 平台配送默认运费模板：固定 6.99（多仓同一卖家 + 配送方 + 配送方式只算一次，按重量分摊到子单）
        JsonNode t = adminOk(
                "POST",
                "/api/admin/v1/fulfillment/freight-templates",
                json.readTree(
                        "{\"name\":\"Chain flat " + tag + "\",\"deliveryBy\":\"PLATFORM\",\"chargeMode\":\"FIXED\","
                                + "\"isDefault\":true,\"rules\":[{\"serviceLevel\":\"STANDARD\",\"regionType\":\"ALL\","
                                + "\"undeliverable\":false,\"firstUnit\":\"1\",\"firstFee\":{\"amount\":\"6.99\",\"currency\":\"USD\"},"
                                + "\"priority\":10},{\"serviceLevel\":\"EXPEDITED\",\"regionType\":\"ALL\",\"undeliverable\":false,"
                                + "\"firstUnit\":\"1\",\"firstFee\":{\"amount\":\"14.99\",\"currency\":\"USD\"},\"priority\":10}]}"));
        assertThat(t.get("templateId").asString()).isNotBlank();
    }

    // ---------------------------------------------------------------- 2. 买家下单并经 stripe-mock + webhook 支付

    @Test
    @Order(2)
    void buyerChecksOutSplitOrderAndPaysThroughStripeWebhook() throws Exception {
        buyer = new Browser();
        buyerId = login(buyer, BUYER_EMAIL);
        addressId = createAddress(buyer, "CO", "80202", "Denver");
        add(offerA, 1);
        add(offerB, 2);

        JsonNode page = checkoutFromCart();
        JsonNode summary = component(page, "summary").get("data");
        // 129.00 + 2 × 19.99 = 168.98；固定运费 6.99；科罗拉多按州基础税率降级估算并收零售配送费
        assertThat(money(summary, "itemAmount")).isEqualByComparingTo("168.98");
        assertThat(money(summary, "freight")).isEqualByComparingTo("6.99");
        assertThat(money(summary, "tax")).isPositive();
        assertThat(money(summary, "regulatoryFee")).isEqualByComparingTo("0.29");
        assertThat(money(summary, "payAmount"))
                .isEqualByComparingTo(money(summary, "itemAmount")
                        .add(money(summary, "freight"))
                        .add(money(summary, "tax"))
                        .add(money(summary, "regulatoryFee")));
        assertThat(page.get("messages").toString()).contains("TAX_ESTIMATED");
        assertThat(component(page, "submitBar").get("data").get("orderCount").asInt())
                .isEqualTo(2);

        JsonNode r = submit(page, "ctoken_chain_paid");
        paidParent = r.get("parentOrderNo").asString();
        paidOrders = new ArrayList<>();
        r.get("orderNos").forEach(n -> paidOrders.add(n.asString()));
        assertThat(paidOrders).hasSize(2);
        // stripe-mock 的确认返回固定样例（requires_payment_method），本次确认按失败返回；真实结果由 webhook 推进
        assertThat(r.get("paymentStatus").asString()).isIn("FAILED", "PROCESSING", "REQUIRES_ACTION");
        assertThat(column("SELECT pay_status FROM parent_order WHERE parent_order_no = ?", paidParent))
                .isEqualTo("UNPAID");
        // 拆单：两张子单分别从 NJ 与 TX 发货，两仓各自预占
        assertThat(jdbc.sql("SELECT warehouse_id FROM trade_order WHERE parent_order_no = ? ORDER BY warehouse_id")
                        .param(paidParent)
                        .query(Long.class)
                        .list())
                .containsExactlyInAnyOrder(nj, tx);
        assertThat(stock(offerA, nj, "locked")).isEqualByComparingTo("1");
        assertThat(stock(offerB, tx, "locked")).isEqualByComparingTo("2");
        // 付款时限默认 15 分钟（库存充足）
        assertThat(Duration.between(
                        dbTime("SELECT created_at FROM parent_order WHERE parent_order_no = ?", paidParent),
                        dbTime("SELECT pay_deadline FROM parent_order WHERE parent_order_no = ?", paidParent)))
                .isEqualTo(Duration.ofMinutes(15));

        // 自签 webhook：金额与父单应付一致（分）
        String pi = paymentIntentOf(paidParent);
        long cents = total(paidParent).movePointRight(2).longValueExact();
        HttpResponse<String> hook = webhook(succeeded("evt_" + UUID.randomUUID(), pi, cents, "ch_" + tag));
        assertThat(hook.statusCode()).as(hook.body()).isEqualTo(200);
        assertThat(body(hook).get("status").asString()).isEqualTo("PUBLISHED");

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(column("SELECT pay_status FROM parent_order WHERE parent_order_no = ?", paidParent))
                    .isEqualTo("PAID");
            assertThat(jdbc.sql("SELECT status FROM trade_order WHERE parent_order_no = ?")
                            .param(paidParent)
                            .query(String.class)
                            .list())
                    .containsOnly("WAIT_SHIP");
            assertThat(stock(offerA, nj, "committed")).isEqualByComparingTo("1");
            assertThat(stock(offerB, tx, "committed")).isEqualByComparingTo("2");
        });
        assertThat(stock(offerA, nj, "locked")).isEqualByComparingTo("0");
        assertThat(stock(offerB, tx, "locked")).isEqualByComparingTo("0");
        // 商品订阅 OrderPaid 累计当日净销量（price_daily.units_sold 的来源，iteration-4 #338）
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(jdbc.sql("SELECT COALESCE(SUM(units_sold), 0) FROM offer_daily_sales WHERE offer_id = ?")
                            .param(offerA)
                            .query(java.math.BigDecimal.class)
                            .single())
                    .isEqualByComparingTo("1");
            assertThat(jdbc.sql("SELECT COALESCE(SUM(units_sold), 0) FROM offer_daily_sales WHERE offer_id = ?")
                            .param(offerB)
                            .query(java.math.BigDecimal.class)
                            .single())
                    .isEqualByComparingTo("2");
        });
        assertThat(stock(offerA, nj, "available")).isEqualByComparingTo("49");
        assertThat(stock(offerB, tx, "available")).isEqualByComparingTo("48");
        assertThat(events.of(OrderPaid.class).stream()
                        .filter(e -> e.parentOrderNo().equals(paidParent))
                        .map(OrderPaid::bizNo))
                .containsExactlyInAnyOrderElementsOf(paidOrders);
        // 业务身份（平台 SPI 计划 A3）：自营实物子单落库 self.vsmall.2c，OrderCreated 与各 OrderPaid 带同一身份，订单查询视图返回它
        assertThat(jdbc.sql("SELECT biz_code FROM trade_order WHERE parent_order_no = ?")
                        .param(paidParent)
                        .query(String.class)
                        .list())
                .containsOnly("self.vsmall.2c");
        assertThat(events.of(OrderCreated.class).stream()
                        .filter(e -> e.bizNo().equals(paidParent))
                        .map(OrderCreated::bizCode))
                .containsExactly("self.vsmall.2c");
        assertThat(events.of(OrderPaid.class).stream()
                        .filter(e -> e.parentOrderNo().equals(paidParent))
                        .map(OrderPaid::bizCode))
                .containsOnly("self.vsmall.2c")
                .hasSize(2);
        assertThat(body(buyer.get("/api/buyer/v1/orders/" + paidOrders.get(0)))
                        .get("bizCode")
                        .asString())
                .isEqualTo("self.vsmall.2c");
        // A3b：售后取订单快照带子单身份；批量接口子单号返回子单身份、父单号返回公共祖先、未知号不返回
        for (String paid : paidOrders) {
            assertThat(tradeInternal.getOrderForAftersale(paid, List.of()).bizCode())
                    .isEqualTo(jdbc.sql("SELECT biz_code FROM trade_order WHERE order_no = ?")
                            .param(paid)
                            .query(String.class)
                            .single());
        }
        assertThat(orderBizCodes.bizCodesByOrderNos(List.of(paidOrders.get(0), paidParent, "NO-SUCH-ORDER")))
                .containsOnly(Map.entry(paidOrders.get(0), "self.vsmall.2c"), Map.entry(paidParent, "self.vsmall.2c"));

        // 订单确认邮件按父单聚合，一封（真实 SMTP → Mailpit）
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(mails(BUYER_EMAIL).stream()
                                .filter(m -> m.subject().equals("Order confirmed: " + paidParent))
                                .count())
                        .isEqualTo(1));
        Mail confirmation = mails(BUYER_EMAIL).stream()
                .filter(m -> m.subject().equals("Order confirmed: " + paidParent))
                .findFirst()
                .orElseThrow();
        assertThat(mailText(confirmation.id()))
                .contains("2 shipments")
                .contains("Chainair Purifier " + tag)
                .contains("Chainair HEPA Filter " + tag)
                .contains("Order total: $" + total(paidParent).toPlainString())
                .contains("(estimated)");

        // 买家看到已支付
        JsonNode result = body(buyer.get("/api/buyer/v1/orders/parents/" + paidParent + "/payment-result"));
        assertThat(result.get("status").asString()).isEqualTo("SUCCEEDED");
        assertThat(result.get("orders")).hasSize(2);
    }

    // ---------------------------------------------------------------- 3. 账本逐笔一致

    @Test
    @Order(3)
    void ledgerMatchesOrderAmountsTaxAndContractLiabilityLineByLine() throws Exception {
        BigDecimal payAmount = total(paidParent);
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(journals(paidParent)).hasSize(1);
            for (String o : paidOrders) {
                assertThat(journals(o)).hasSize(1);
            }
        });
        // 父单：收款（借 渠道清算 / 贷 待匹配收款）= 父单应付
        JsonNode collect = journals(paidParent).get(0);
        assertBalanced(collect);
        assertThat(posting(collect, "PLATFORM_CLEARING:STRIPE", "D")).isEqualByComparingTo(payAmount);
        assertThat(posting(collect, "BUYER_RECEIPT_SUSPENSE", "C")).isEqualByComparingTo(payAmount);

        BigDecimal suspense = posting(collect, "BUYER_RECEIPT_SUSPENSE", "D").subtract(payAmount);
        BigDecimal feeTotal = BigDecimal.ZERO;
        int estimated = 0;
        for (String o : paidOrders) {
            Map<String, Object> order = jdbc.sql(
                            "SELECT item_amount, discount_amount, freight_amount, shipping_discount_amount, tax_amount,"
                                    + " regulatory_fee_amount, pay_amount, tax_estimated FROM trade_order WHERE order_no = ?")
                    .param(o)
                    .query()
                    .singleRow();
            BigDecimal contract = dec(order, "item_amount")
                    .subtract(dec(order, "discount_amount"))
                    .add(dec(order, "freight_amount"))
                    .subtract(dec(order, "shipping_discount_amount"));
            BigDecimal taxes = dec(order, "tax_amount").add(dec(order, "regulatory_fee_amount"));
            // 子单金额自洽：商品与运费净额 + 税 + 州规定费用 = 子单应付；与金额明细之和一致
            assertThat(contract.add(taxes)).isEqualByComparingTo(dec(order, "pay_amount"));
            assertThat(jdbc.sql("SELECT SUM(amount) FROM order_amount_detail WHERE order_no = ?")
                            .param(o)
                            .query(BigDecimal.class)
                            .single())
                    .isEqualByComparingTo(dec(order, "pay_amount"));

            JsonNode j = journals(o).get(0);
            assertBalanced(j);
            assertThat(posting(j, "BUYER_RECEIPT_SUSPENSE", "D")).isEqualByComparingTo(dec(order, "pay_amount"));
            assertThat(posting(j, "DEFERRED_REVENUE", "C")).as("合同负债 " + o).isEqualByComparingTo(contract);
            assertThat(posting(j, "SALES_TAX_PAYABLE", "C")).as("应交销售税 " + o).isEqualByComparingTo(taxes);
            suspense = suspense.add(posting(j, "BUYER_RECEIPT_SUSPENSE", "D"));
            feeTotal = feeTotal.add(dec(order, "regulatory_fee_amount"));
            if (Boolean.TRUE.equals(order.get("tax_estimated"))
                    || Integer.valueOf(1).equals(order.get("tax_estimated"))) {
                estimated++;
            }
        }
        // 待匹配收款在父单上抵消为 0：Σ 子单实付 = 父单实付
        assertThat(suspense).isEqualByComparingTo("0");
        // 州规定费用（CO 零售配送费，每笔零售一次）只落在一张子单
        assertThat(feeTotal).isEqualByComparingTo("0.29");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM trade_order WHERE parent_order_no = ? AND regulatory_fee_amount > 0")
                        .param(paidParent)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        // 降级估算：两张子单都打标，且不提交税务交易（等补算，变更 #99）
        assertThat(estimated).isEqualTo(2);
        assertThat(column("SELECT tax_estimated FROM parent_order WHERE parent_order_no = ?", paidParent))
                .isIn("1", "true");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM tax_transaction WHERE order_no IN (?, ?)")
                        .params(paidOrders.get(0), paidOrders.get(1))
                        .query(Long.class)
                        .single())
                .isZero();
        assertNoStuckEventListeners();

        // 两张子单登记税务补算；stripe-mock 下 Stripe Tax 仍不可用（功能开关关闭 → 估算），补算任务不提交、留在 PENDING
        assertThat(jdbc.sql("SELECT status FROM order_tax_recalc WHERE parent_order_no = ?")
                        .param(paidParent)
                        .query(String.class)
                        .list())
                .containsExactly("PENDING", "PENDING");
        TaxRecalcService.RunResult run = taxRecalc.runOnce();
        assertThat(run.committed()).isZero();
        assertThat(jdbc.sql(
                                "SELECT status FROM order_tax_recalc WHERE parent_order_no = ? AND last_error = 'ENGINE_UNAVAILABLE'")
                        .param(paidParent)
                        .query(String.class)
                        .list())
                .containsExactly("PENDING", "PENDING");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM tax_transaction WHERE order_no IN (?, ?)")
                        .params(paidOrders.get(0), paidOrders.get(1))
                        .query(Long.class)
                        .single())
                .isZero();
    }

    // ---------------------------------------------------------------- 4. 不付款：超时关单释放库存

    @Test
    @Order(4)
    void unpaidOrderIsClosedByTheTimeoutJobAndReleasesStockInBothWarehouses() throws Exception {
        // 付款时限是可热调运行参数（sys_config trade.pay-timeout）：演示与测试临时调短，15 分钟默认值已在上一单验证
        setConfig("trade.pay-timeout", "PT15S", "DURATION");
        setConfig("trade.pay-timeout-grace", "PT1S", "DURATION");
        try {
            add(offerA, 2);
            add(offerB, 1);
            JsonNode page = checkoutFromCart();
            JsonNode r = submit(page, "ctoken_chain_unpaid");
            String parent = r.get("parentOrderNo").asString();
            assertThat(r.get("orderNos")).hasSize(2);
            assertThat(stock(offerA, nj, "locked")).isEqualByComparingTo("2");
            assertThat(stock(offerB, tx, "locked")).isEqualByComparingTo("1");
            assertThat(redis.opsForValue().get("trade:unpaid:ACCOUNT:" + buyerId))
                    .isEqualTo("1");
            assertThat(Duration.between(
                            dbTime("SELECT created_at FROM parent_order WHERE parent_order_no = ?", parent),
                            dbTime("SELECT pay_deadline FROM parent_order WHERE parent_order_no = ?", parent)))
                    .isEqualTo(Duration.ofSeconds(15));

            // 未到期：任务不关单
            assertThat(runPayTimeoutJob()).isZero();
            assertThat(column("SELECT pay_status FROM parent_order WHERE parent_order_no = ?", parent))
                    .isEqualTo("UNPAID");

            // 到期 + 宽限后：真实的付款超时关单任务（先 tryClose 再关单、unlock、回退配额、发 OrderClosed）
            await().atMost(Duration.ofSeconds(60))
                    .pollInterval(Duration.ofSeconds(2))
                    .untilAsserted(() -> {
                        runPayTimeoutJob();
                        assertThat(column("SELECT pay_status FROM parent_order WHERE parent_order_no = ?", parent))
                                .isEqualTo("CLOSED");
                    });
            assertThat(jdbc.sql("SELECT status FROM trade_order WHERE parent_order_no = ?")
                            .param(parent)
                            .query(String.class)
                            .list())
                    .containsOnly("CLOSED");
            assertThat(jdbc.sql("SELECT close_reason FROM trade_order WHERE parent_order_no = ?")
                            .param(parent)
                            .query(String.class)
                            .list())
                    .containsOnly("PAY_TIMEOUT");
            assertThat(stock(offerA, nj, "locked")).isEqualByComparingTo("0");
            assertThat(stock(offerB, tx, "locked")).isEqualByComparingTo("0");
            assertThat(stock(offerA, nj, "available")).isEqualByComparingTo("49");
            assertThat(stock(offerB, tx, "available")).isEqualByComparingTo("48");
            await().atMost(Duration.ofSeconds(10))
                    .untilAsserted(() -> assertThat(events.of(OrderClosed.class).stream()
                                    .filter(e -> e.parentOrderNo().equals(parent))
                                    .count())
                            .isEqualTo(2));
            await().atMost(Duration.ofSeconds(10))
                    .untilAsserted(() -> assertThat(redis.opsForValue().get("trade:unpaid:ACCOUNT:" + buyerId))
                            .isEqualTo("0"));
            // 支付单关闭（tryClose）：之后不能再付款
            assertThat(column("SELECT status FROM pay_order WHERE parent_order_no = ?", parent))
                    .isEqualTo("CLOSED");
            assertNoStuckEventListeners();
            // 计数与订单一致：校正任务没有差异
            assertThat(reconciler.reconcileUnpaid().mismatched()).isZero();
            assertThat(reconciler.reconcileLimits().mismatched()).isZero();
        } finally {
            jdbc.sql("DELETE FROM sys_config WHERE config_key IN ('trade.pay-timeout', 'trade.pay-timeout-grace')")
                    .update();
            sysConfig.invalidate();
        }
    }

    // ---------------------------------------------------------------- 5. 营销：满减 + 券下单（迭代 3 切片 2）

    @Test
    @Order(5)
    void thresholdPromotionAndCouponOrderAmountsMatchDetailsAndCouponIsUsed() throws Exception {
        String promotionId = adminOk(
                        "POST",
                        "/api/admin/v1/promotion/promotions",
                        Map.of(
                                "type", "ORDER_THRESHOLD",
                                "name", "Spend 100 save 10 " + tag,
                                "tiers",
                                        List.of(Map.of(
                                                "threshold", Map.of("amount", "100.00", "currency", "USD"),
                                                "discount", Map.of("amount", "10.00", "currency", "USD"))),
                                "startAt",
                                        java.time.Instant.now().minusSeconds(60).toString(),
                                "budget", Map.of("amount", "1000.00", "currency", "USD")))
                .get("id")
                .asString();
        adminOk("POST", "/api/admin/v1/promotion/promotions/" + promotionId + "/status", Map.of("status", "ACTIVE"));
        String templateId = adminOk(
                        "POST",
                        "/api/admin/v1/promotion/templates",
                        Map.of(
                                "name",
                                "$5 off " + tag,
                                "type",
                                "AMOUNT_OFF",
                                "faceValue",
                                Map.of("amount", "5.00", "currency", "USD"),
                                "validityType",
                                "RELATIVE",
                                "validDays",
                                30,
                                "distribution",
                                "CLAIM",
                                "perUserLimit",
                                1,
                                "budget",
                                Map.of("amount", "500.00", "currency", "USD")))
                .get("id")
                .asString();
        adminOk("POST", "/api/admin/v1/promotion/templates/" + templateId + "/status", Map.of("status", "ACTIVE"));
        try {
            // 商品页可领券 → 领取（幂等）
            JsonNode claimable = body(buyer.get("/api/buyer/v1/coupons/claimable?offerId=" + offerA));
            assertThat(claimable.toString()).contains(templateId);
            String claim = "{\"templateId\":\"" + templateId + "\",\"requestId\":\"claim-" + tag + "\"}";
            JsonNode coupon = body(buyer.post("/api/buyer/v1/coupons/claim", claim));
            String couponId = coupon.get("couponId").asString();
            assertThat(body(buyer.post("/api/buyer/v1/coupons/claim", claim))
                            .get("couponId")
                            .asString())
                    .isEqualTo(couponId);
            assertThat(body(buyer.get("/api/buyer/v1/coupons?tab=AVAILABLE")).toString())
                    .contains(couponId);

            // 券详情与按券筛选的搜索（小程序券详情页，cn-#56）
            JsonNode detail = body(buyer.get("/api/buyer/v1/coupons/" + couponId));
            assertThat(detail.get("couponId").asString()).isEqualTo(couponId);
            assertThat(detail.get("templateId").asString()).isEqualTo(templateId);
            assertThat(detail.get("status").asString()).isEqualTo("AVAILABLE");
            assertThat(detail.get("scope").get("allItems").asBoolean()).isTrue();
            assertThat(detail.get("qualifyingItemsPath").asString()).isEqualTo("/search?coupon=" + templateId);
            assertThat(buyer.get("/api/buyer/v1/coupons/999999999").statusCode())
                    .isEqualTo(404);
            assertThat(new Browser().get("/api/buyer/v1/coupons/" + couponId).statusCode())
                    .isEqualTo(401);
            JsonNode byCoupon = body(buyer.get("/api/buyer/v1/catalog/search?coupon=" + templateId));
            assertThat(byCoupon.get("coupon").get("id").asString()).isEqualTo(templateId);
            assertThat(byCoupon.get("coupon").get("label").asString()).isEqualTo("$5 off " + tag);
            assertThat(byCoupon.path("promotion").isMissingNode()
                            || byCoupon.path("promotion").isNull())
                    .isTrue();
            JsonNode unknownCoupon = body(buyer.get("/api/buyer/v1/catalog/search?coupon=999999999"));
            assertThat(unknownCoupon.get("total").asLong()).isZero();
            assertThat(unknownCoupon.path("coupon").isMissingNode()
                            || unknownCoupon.path("coupon").isNull())
                    .isTrue();
            assertThat(buyer.get("/api/buyer/v1/catalog/search?coupon=" + templateId + "&promotion=" + promotionId)
                            .statusCode())
                    .isEqualTo(400);

            add(offerA, 1);
            add(offerB, 2);
            JsonNode page = checkoutFromCart();
            JsonNode summary = component(page, "summary").get("data");
            assertThat(money(summary, "itemAmount")).isEqualByComparingTo("168.98");
            assertThat(money(summary, "orderPromo")).isEqualByComparingTo("10.00");
            assertThat(money(summary, "coupon")).isEqualByComparingTo("5.00");
            JsonNode couponComponent = component(page, "coupon").get("data");
            assertThat(couponComponent.get("options").get(0).get("couponId").asString())
                    .isEqualTo(couponId);
            assertThat(couponComponent.get("options").get(0).get("selected").asBoolean())
                    .isTrue();

            JsonNode r = submit(page, "ctoken_chain_promo");
            String parent = r.get("parentOrderNo").asString();
            assertThat(column("SELECT status FROM coupon WHERE id = ?", couponId))
                    .isEqualTo("LOCKED");

            String pi = paymentIntentOf(parent);
            long cents = total(parent).movePointRight(2).longValueExact();
            HttpResponse<String> hook = webhook(succeeded("evt_" + UUID.randomUUID(), pi, cents, "ch_p" + tag));
            assertThat(hook.statusCode()).as(hook.body()).isEqualTo(200);
            await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
                assertThat(column("SELECT pay_status FROM parent_order WHERE parent_order_no = ?", parent))
                        .isEqualTo("PAID");
                assertThat(column("SELECT status FROM coupon WHERE id = ?", couponId))
                        .isEqualTo("USED");
            });

            // 金额明细：满减 10 与券 5 按行分摊（含尾差）落到两张子单，来源为活动 id 与券 id，出资方 PLATFORM
            List<Map<String, Object>> details = jdbc.sql(
                            "SELECT d.type AS component, d.source_id, d.bearer, d.amount FROM order_amount_detail d"
                                    + " JOIN trade_order o ON o.order_no = d.order_no WHERE o.parent_order_no = ?"
                                    + " AND d.type IN ('ORDER_PROMO', 'COUPON')")
                    .param(parent)
                    .query()
                    .listOfRows();
            BigDecimal promo = BigDecimal.ZERO;
            BigDecimal couponTotal = BigDecimal.ZERO;
            for (Map<String, Object> d : details) {
                assertThat(d.get("bearer")).isEqualTo("PLATFORM");
                if ("ORDER_PROMO".equals(d.get("component"))) {
                    assertThat(d.get("source_id")).isEqualTo(promotionId);
                    promo = promo.add((BigDecimal) d.get("amount"));
                } else {
                    assertThat(d.get("source_id")).isEqualTo(couponId);
                    couponTotal = couponTotal.add((BigDecimal) d.get("amount"));
                }
            }
            assertThat(promo).isEqualByComparingTo("-10.00");
            assertThat(couponTotal).isEqualByComparingTo("-5.00");
            // 子单折扣 = 明细；子单应付 = 明细之和；父单应付 = 子单之和
            BigDecimal paySum = BigDecimal.ZERO;
            BigDecimal discountSum = BigDecimal.ZERO;
            for (String o : jdbc.sql("SELECT order_no FROM trade_order WHERE parent_order_no = ?")
                    .param(parent)
                    .query(String.class)
                    .list()) {
                Map<String, Object> order = jdbc.sql(
                                "SELECT discount_amount, pay_amount FROM trade_order WHERE order_no = ?")
                        .param(o)
                        .query()
                        .singleRow();
                assertThat(jdbc.sql("SELECT SUM(amount) FROM order_amount_detail WHERE order_no = ?")
                                .param(o)
                                .query(BigDecimal.class)
                                .single())
                        .isEqualByComparingTo(dec(order, "pay_amount"));
                paySum = paySum.add(dec(order, "pay_amount"));
                discountSum = discountSum.add(dec(order, "discount_amount"));
            }
            assertThat(discountSum).isEqualByComparingTo("15.00");
            assertThat(paySum).isEqualByComparingTo(total(parent));
            // 营销占用：活动预算与券模板预算已用 = 实际优惠，占用 USED
            assertThat(jdbc.sql("SELECT used_amount FROM promotion WHERE id = ?")
                            .param(Long.parseLong(promotionId))
                            .query(BigDecimal.class)
                            .single())
                    .isEqualByComparingTo("10.00");
            assertThat(jdbc.sql("SELECT status FROM promotion_usage WHERE parent_order_no = ?")
                            .param(parent)
                            .query(String.class)
                            .list())
                    .containsOnly("USED")
                    .hasSize(2);
            assertNoStuckEventListeners();
        } finally {
            adminOk("POST", "/api/admin/v1/promotion/promotions/" + promotionId + "/status", Map.of("status", "ENDED"));
            adminOk("POST", "/api/admin/v1/promotion/templates/" + templateId + "/status", Map.of("status", "ENDED"));
        }
    }

    // ---------------------------------------------------------------- 6. PayPal（迭代 5 切片 5E）：买家真实 HTTP 全链路

    /**
     * 结算页选 PayPal：收银台选项 → 落单前建 PayPal 订单（金额 = 应付）→ 模拟服务批准 → 提交（methodType = PAYPAL）→ capture 同步成功 →
     * 父单 PAID、子单 WAIT_SHIP、订单详情“PayPal”；付款风控按 PAYPAL 身份类型（限购身份写入父单，合并身份登记在 CARD 类、以 PAYPAL: 前缀区分）。
     */
    @Test
    @Order(6)
    void buyerPaysWithPayPalThroughTheCheckoutPage() throws Exception {
        add(offerA, 1);
        add(offerB, 1);
        JsonNode page = checkoutFromCart();
        String sid = page.get("sid").asString();
        String token =
                component(page, "submitBar").get("data").get("submitToken").asString();
        String pay = component(page, "summary")
                .get("data")
                .get("payAmount")
                .get("amount")
                .asString();

        JsonNode options = body(buyer.get("/api/buyer/v1/payment-methods/options?amount=" + pay));
        JsonNode paypal = null;
        for (JsonNode o : options) {
            if ("PAYPAL".equals(o.get("method").asString())) {
                paypal = o;
            }
        }
        assertThat(paypal).as(options.toString()).isNotNull();
        assertThat(paypal.get("provider").asString()).isEqualTo("paypal");
        assertThat(paypal.get("clientConfig").get("environment").asString()).isEqualTo("mock");

        HttpResponse<String> created = buyer.post(
                "/api/buyer/v1/checkout/sessions/" + sid + "/paypal-order", "{\"submitToken\":\"" + token + "\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(200);
        String orderId = body(created).get("orderId").asString();
        assertThat(body(created).get("amount").get("amount").asString()).isEqualTo(pay);
        // 不是当前提交令牌：拒绝
        HttpResponse<String> stale =
                buyer.post("/api/buyer/v1/checkout/sessions/" + sid + "/paypal-order", "{\"submitToken\":\"stale\"}");
        assertThat(stale.statusCode()).isEqualTo(409);
        assertThat(body(stale).get("code").asString()).isEqualTo("CHECKOUT_SUBMIT_TOKEN_INVALID");

        HttpResponse<String> approved = HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(URI.create(paypalBase() + "/_mock/orders/" + orderId + "/approve"))
                                .POST(HttpRequest.BodyPublishers.noBody())
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertThat(approved.statusCode()).as(approved.body()).isEqualTo(200);

        HttpResponse<String> submitted = buyer.post(
                "/api/buyer/v1/checkout/sessions/" + sid + "/submit",
                "{\"expectVersion\":" + page.get("version").asLong() + ",\"submitToken\":\"" + token
                        + "\",\"expectedPayAmount\":{\"amount\":\"" + pay + "\",\"currency\":\"USD\"},"
                        + "\"paymentMethod\":{\"methodType\":\"PAYPAL\",\"confirmationRef\":\"" + orderId + "\"}}");
        assertThat(submitted.statusCode()).as(submitted.body()).isEqualTo(200);
        JsonNode r = body(submitted);
        assertThat(r.get("paymentStatus").asString()).isEqualTo("SUCCEEDED");
        String parent = r.get("parentOrderNo").asString();
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(column("SELECT pay_status FROM parent_order WHERE parent_order_no = ?", parent))
                    .isEqualTo("PAID");
            assertThat(jdbc.sql("SELECT status FROM trade_order WHERE parent_order_no = ?")
                            .param(parent)
                            .query(String.class)
                            .list())
                    .containsOnly("WAIT_SHIP");
        });
        String orderNo = r.get("orderNos").get(0).asString();
        assertThat(body(buyer.get("/api/buyer/v1/orders/" + orderNo))
                        .get("paymentMethodBrief")
                        .asString())
                .isEqualTo("PayPal");

        // 付款风控：支付方式身份（payer id 的 HMAC）写入父单；合并身份按 PAYPAL 类型规范化后登记在 CARD 类
        String identity = jdbc.sql(
                        "SELECT t.card_fingerprint FROM pay_transaction t JOIN pay_order o ON o.pay_no = t.pay_no"
                                + " WHERE o.parent_order_no = ? AND t.status = 'SUCCEEDED'")
                .param(parent)
                .query(String.class)
                .single();
        assertThat(column(
                        "SELECT JSON_UNQUOTE(JSON_EXTRACT(risk_identity, '$.paymentIdentityHash')) FROM parent_order"
                                + " WHERE parent_order_no = ?",
                        parent))
                .isEqualTo(identity);
        String linked = ctx.getBean(com.yuanyuan.user.api.RiskApi.class)
                .identityKeys(null, null, null, new com.yuanyuan.user.api.RiskApi.PaymentIdentity("PAYPAL", identity))
                .paymentIdentityHash();
        assertThat(linked).isNotNull();
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(
                        () -> assertThat(jdbc.sql("SELECT COUNT(*) FROM risk_identity_link WHERE identity_type = 'CARD'"
                                                + " AND identity_hash = ? AND user_id = ?")
                                        .param(linked)
                                        .param(Long.parseLong(buyerId))
                                        .query(Long.class)
                                        .single())
                                .isEqualTo(1L));
        assertNoStuckEventListeners();
    }

    /**
     * 各模块之间的事件监听全部完成（事件发布登记没有未完成项）；搜索索引监听除外（本测试不启动 OpenSearch，测试配置指向不可达地址）。
     */
    @Test
    @Order(7)
    void tagsAndBuyerAttributesReachSplitPromotionOrderFulfillmentAndAftersale() throws Exception {
        String[] parts = jdbc.sql("SELECT category_id, brand_id FROM product WHERE id ="
                        + " (SELECT product_id FROM offer WHERE id = ?)")
                .param(Long.parseLong(offerA))
                .query((rs, i) -> new String[] {rs.getString(1), rs.getString(2)})
                .single();
        String sofa = offer(family(parts[0], parts[1], "Sofa"), "SOFA", "Chainair Sofa " + tag, 40);
        String lamp = offer(family(parts[0], parts[1], "Lamp"), "LAMP", "Chainair Lamp " + tag, 3);
        lampOffer = lamp;
        adminOk("POST", "/api/admin/v1/prices/changes", priceChange(sofa, "200.00"));
        adminOk("POST", "/api/admin/v1/prices/changes", priceChange(lamp, "50.00"));
        inbound(nj, sofa, 10);
        inbound(nj, lamp, 10);
        for (String o : List.of(sofa, lamp)) {
            await().atMost(Duration.ofSeconds(20))
                    .untilAsserted(() -> assertThat(adminOk("GET", "/api/admin/v1/offers/" + o, null)
                                    .get("status")
                                    .asString())
                            .isEqualTo("ON_SHELF"));
        }

        // 标签：大件单独成组；不退不换；能力标 plat.no_cart 拒绝加购。可选属性：礼品装箱单
        adminOk("POST", "/api/admin/v1/tags/entities/OFFER/" + sofa, Map.of("code", "plat.oversize"));
        adminOk("POST", "/api/admin/v1/tags/entities/OFFER/" + sofa, Map.of("code", "plat.final_sale"));
        adminOk(
                "PUT",
                "/api/admin/v1/tags/offers/" + lamp + "/attr-options",
                Map.of("options", List.of(Map.of("code", "plat.packing_slip", "values", List.of("STANDARD", "GIFT")))));

        // 只圈大件的满减：Lamp 不计入门槛
        String promo = adminOk(
                        "POST",
                        "/api/admin/v1/promotion/promotions",
                        Map.of(
                                "type", "ORDER_THRESHOLD",
                                "name", "Oversize save 7 " + tag,
                                "tiers",
                                        List.of(Map.of(
                                                "threshold", Map.of("amount", "100.00", "currency", "USD"),
                                                "discount", Map.of("amount", "7.00", "currency", "USD"))),
                                "startAt",
                                        java.time.Instant.now().minusSeconds(60).toString(),
                                "budget", Map.of("amount", "1000.00", "currency", "USD"),
                                "scope", Map.of("tagCodes", List.of("plat.oversize"))))
                .get("id")
                .asString();
        adminOk("POST", "/api/admin/v1/promotion/promotions/" + promo + "/status", Map.of("status", "ACTIVE"));

        // 加购：值不合法拒绝；合法选择带 attr_key
        HttpResponse<String> bad = buyer.post(
                "/api/buyer/v1/cart/items",
                "{\"offerId\":\"" + lamp + "\",\"quantity\":\"1\",\"extAttrs\":{\"plat.packing_slip\":\"NOPE\"}}");
        assertThat(bad.statusCode()).as(bad.body()).isEqualTo(400);
        assertThat(bad.body()).contains("TRADE_EXT_ATTR_INVALID");
        HttpResponse<String> ok = buyer.post(
                "/api/buyer/v1/cart/items",
                "{\"offerId\":\"" + lamp + "\",\"quantity\":\"1\",\"extAttrs\":{\"plat.packing_slip\":\"GIFT\"}}");
        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(200);
        assertThat(jdbc.sql("SELECT attr_key FROM cart_item WHERE user_id = ? AND offer_id = ?")
                        .param(Long.parseLong(buyerId))
                        .param(Long.parseLong(lamp))
                        .query(String.class)
                        .single())
                .hasSize(16);
        // 购物车改参数：attr_key 跟着变；改回去
        String beforeKey = lampAttrKey();
        JsonNode cartPage = body(buyer.get("/api/buyer/v1/cart"));
        String lampLine = lampLineKey(cartPage, lamp);
        JsonNode changedCart = body(buyer.post(
                "/api/buyer/v1/cart/actions",
                "{\"expectVersion\":" + cartPage.get("version").asLong() + ",\"requestSeq\":1,\"actions\":["
                        + "{\"type\":\"CHANGE_LINE_ATTRS\",\"lineKey\":\"" + lampLine
                        + "\",\"extAttrs\":{\"plat.packing_slip\":\"STANDARD\"}}]}"));
        assertThat(lampAttrKey()).isNotEqualTo(beforeKey);
        // 再加一行同商品选 GIFT，把 STANDARD 行改成 GIFT：撞行合并为一行两件
        assertThat(buyer.post(
                                "/api/buyer/v1/cart/items",
                                "{\"offerId\":\"" + lamp
                                        + "\",\"quantity\":\"1\",\"extAttrs\":{\"plat.packing_slip\":\"GIFT\"}}")
                        .statusCode())
                .isEqualTo(200);
        JsonNode twoLines = body(buyer.get("/api/buyer/v1/cart"));
        String standardLine = lampLineKeyWith(twoLines, lamp, "STANDARD");
        body(buyer.post(
                "/api/buyer/v1/cart/actions",
                "{\"expectVersion\":" + twoLines.get("version").asLong() + ",\"requestSeq\":2,\"actions\":["
                        + "{\"type\":\"CHANGE_LINE_ATTRS\",\"lineKey\":\"" + standardLine
                        + "\",\"extAttrs\":{\"plat.packing_slip\":\"GIFT\"}}]}"));
        assertThat(jdbc.sql("SELECT quantity FROM cart_item WHERE user_id = ? AND offer_id = ?")
                        .param(Long.parseLong(buyerId))
                        .param(Long.parseLong(lamp))
                        .query(java.math.BigDecimal.class)
                        .single())
                .isEqualByComparingTo("2");
        JsonNode finalCart = body(buyer.get("/api/buyer/v1/cart"));
        body(buyer.post(
                "/api/buyer/v1/cart/actions",
                "{\"expectVersion\":" + finalCart.get("version").asLong() + ",\"requestSeq\":3,\"actions\":["
                        + "{\"type\":\"CHANGE_QTY\",\"lineKey\":\"" + lampLineKey(finalCart, lamp)
                        + "\",\"quantity\":\"1\"}]}"));
        assertThat(changedCart.get("version").asLong()).isPositive();
        add(sofa, 1);

        JsonNode created = checkoutFromCart();
        // 结算页改参数只改会话：改成 STANDARD 再改回 GIFT，非法值被拒
        String checkoutLine = jdbc.sql("SELECT id FROM cart_item WHERE user_id = ? AND offer_id = ?")
                .param(Long.parseLong(buyerId))
                .param(Long.parseLong(lamp))
                .query(String.class)
                .single();
        JsonNode page = checkoutAttr(created, checkoutLine, "STANDARD", 200);
        page = checkoutAttr(page, checkoutLine, "GIFT", 200);
        checkoutAttr(page, checkoutLine, "NOPE", 400);
        page = body(
                buyer.get("/api/buyer/v1/checkout/sessions/" + page.get("sid").asString()));
        // 同仓，但大件单独成组：两张子单
        assertThat(component(page, "submitBar").get("data").get("orderCount").asInt())
                .isEqualTo(2);
        assertThat(money(component(page, "summary").get("data"), "orderPromo")).isEqualByComparingTo("7.00");

        JsonNode r = submit(page, "ctoken_chain_tags");
        String parent = r.get("parentOrderNo").asString();
        assertThat(r.get("orderNos")).hasSize(2);
        adminOk("POST", "/api/admin/v1/promotion/promotions/" + promo + "/status", Map.of("status", "ENDED"));

        // 订单行快照
        assertThat(column(
                        "SELECT JSON_UNQUOTE(JSON_EXTRACT(ext_attrs, '$.\"plat.packing_slip\"')) FROM order_item WHERE offer_id = ?"
                                + " AND order_no IN (SELECT order_no FROM trade_order WHERE parent_order_no = '"
                                + parent
                                + "')",
                        lamp))
                .isEqualTo("GIFT");
        assertThat(column(
                        "SELECT JSON_LENGTH(tags) FROM order_item WHERE offer_id = ? AND order_no IN"
                                + " (SELECT order_no FROM trade_order WHERE parent_order_no = '" + parent + "')",
                        sofa))
                .isEqualTo("2");

        // 支付成功 → 履约单带作业指引
        String pi = paymentIntentOf(parent);
        long cents = total(parent).movePointRight(2).longValueExact();
        assertThat(webhook(succeeded("evt_tags_" + tag, pi, cents, "ch_tags_" + tag))
                        .statusCode())
                .isEqualTo(200);
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(jdbc.sql(
                                        "SELECT d.work_instructions FROM delivery_order d"
                                                + " JOIN fulfillment_order f ON f.fulfillment_no = d.fulfillment_no"
                                                + " WHERE f.order_no IN (SELECT order_no FROM trade_order WHERE parent_order_no = :p)")
                                .param("p", parent)
                                .query(String.class)
                                .list()
                                .toString())
                        .contains("GIFT SLIP, no prices: Chainair Lamp")
                        .contains("OVERSIZE, two-person handling: Chainair Sofa"));

        // 售后：不退不换的大件没有无理由退货窗口（买家仍可按质量问题申请），普通商品有
        String sofaOrder = column(
                "SELECT order_no FROM order_item WHERE offer_id = ? AND order_no IN"
                        + " (SELECT order_no FROM trade_order WHERE parent_order_no = '" + parent + "')",
                sofa);
        var forAftersale = tradeInternal.getOrderForAftersale(sofaOrder, null);
        assertThat(forAftersale.items().getFirst().extAttrs()).containsKey("plat.final_sale");

        // 订单标：物化到子单、不动订单版本；不适用的层级被拒；撤销留记录
        Integer orderVersion = jdbc.sql("SELECT version FROM trade_order WHERE order_no = ?")
                .param(sofaOrder)
                .query(Integer.class)
                .single();
        JsonNode orderTags =
                adminOk("POST", "/api/admin/v1/tags/entities/ORDER/" + sofaOrder, Map.of("code", "plat.expedited"));
        assertThat(orderTags.get(0).get("status").asString()).isEqualTo("ACTIVE");
        assertThat(column("SELECT tags FROM trade_order WHERE order_no = ?", sofaOrder))
                .contains("plat.expedited");
        assertThat(jdbc.sql("SELECT version FROM trade_order WHERE order_no = ?")
                        .param(sofaOrder)
                        .query(Integer.class)
                        .single())
                .isEqualTo(orderVersion);
        HttpResponse<String> wrongLevel = admin.send(
                "POST", "/api/admin/v1/tags/entities/PARENT_ORDER/" + parent, "{\"code\":\"plat.expedited\"}", true);
        assertThat(wrongLevel.body()).contains("TRADE_ORDER_TAG_NOT_ALLOWED");
        JsonNode revoked =
                adminOk("DELETE", "/api/admin/v1/tags/entities/ORDER/" + sofaOrder + "/plat.expedited", null);
        assertThat(revoked.get(0).get("status").asString()).isEqualTo("REVOKED");
        assertThat(jdbc.sql("SELECT tags FROM trade_order WHERE order_no = ?")
                        .param(sofaOrder)
                        .query(String.class)
                        .optional())
                .isEmpty();

        // 必选属性：加购没选被拒；立即购买建会话不校验，提交时阻断
        adminOk(
                "PUT",
                "/api/admin/v1/tags/offers/" + lamp + "/attr-options",
                Map.of(
                        "options",
                        List.of(Map.of("code", "plat.packing_slip", "values", List.of("GIFT"), "required", true))));
        HttpResponse<String> missing =
                buyer.post("/api/buyer/v1/cart/items", "{\"offerId\":\"" + lamp + "\",\"quantity\":\"1\"}");
        assertThat(missing.body()).contains("TRADE_EXT_ATTR_REQUIRED");
        JsonNode buyNow = body(buyer.post(
                "/api/buyer/v1/checkout/sessions",
                "{\"source\":\"BUY_NOW\",\"addressId\":\"" + addressId + "\",\"buyNowLines\":[{\"offerId\":\"" + lamp
                        + "\",\"quantity\":\"1\"}]}"));
        HttpResponse<String> blocked = buyer.post(
                "/api/buyer/v1/checkout/sessions/" + buyNow.get("sid").asString() + "/submit",
                "{\"expectVersion\":" + buyNow.get("version").asLong() + ",\"submitToken\":\""
                        + component(buyNow, "submitBar")
                                .get("data")
                                .get("submitToken")
                                .asString()
                        + "\",\"expectedPayAmount\":{\"amount\":\""
                        + component(buyNow, "summary")
                                .get("data")
                                .get("payAmount")
                                .get("amount")
                                .asString()
                        + "\",\"currency\":\"USD\"},\"paymentMethod\":{\"methodType\":\"CARD\",\"confirmationRef\":\"ctoken_tags_req\"}}");
        assertThat(blocked.body()).contains("TRADE_EXT_ATTR_REQUIRED");
        adminOk("PUT", "/api/admin/v1/tags/offers/" + lamp + "/attr-options", Map.of("options", List.of()));

        // 不可加购：规则打标不走，直接运营打标后被拒
        adminOk("POST", "/api/admin/v1/tags/entities/OFFER/" + lamp, Map.of("code", "plat.no_cart"));
        HttpResponse<String> denied =
                buyer.post("/api/buyer/v1/cart/items", "{\"offerId\":\"" + lamp + "\",\"quantity\":\"1\"}");
        assertThat(denied.body()).contains("TRADE_CART_NOT_ALLOWED");
        adminOk("DELETE", "/api/admin/v1/tags/entities/OFFER/" + lamp + "/plat.no_cart", null);

        // 不可售：提交时阻断（计价 OFFER_UNAVAILABLE）；不可搜索：位 0 物化
        adminOk("POST", "/api/admin/v1/tags/entities/OFFER/" + lamp, Map.of("code", "plat.no_search"));
        assertThat(jdbc.sql("SELECT cap_flags FROM offer WHERE id = ?")
                        .param(Long.parseLong(lamp))
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        adminOk("DELETE", "/api/admin/v1/tags/entities/OFFER/" + lamp + "/plat.no_search", null);
        assertThat(jdbc.sql("SELECT cap_flags FROM offer WHERE id = ?")
                        .param(Long.parseLong(lamp))
                        .query(Long.class)
                        .single())
                .isZero();
        assertNoStuckEventListeners();
    }

    /** 功能收尾 E（变更 iteration-5 #410、#412）：换规格保留属性；运营改必选后，已在购物车的行能看到提示、在购物车或结算页补选。 */
    @Test
    @Order(9)
    void requiredAttrsCanBeFixedInTheCartAndAtCheckoutAndChangeSkuKeepsWhatIsSupported() throws Exception {
        String[] parts = jdbc.sql("SELECT category_id, brand_id FROM product WHERE id ="
                        + " (SELECT product_id FROM offer WHERE id = ?)")
                .param(Long.parseLong(offerA))
                .query((rs, i) -> new String[] {rs.getString(1), rs.getString(2)})
                .single();
        String color = adminOk(
                        "POST",
                        "/api/admin/v1/catalog/attributes",
                        Map.of(
                                "code",
                                "chain_color_" + tag,
                                "name",
                                "Color",
                                "type",
                                "VARIANT",
                                "inputType",
                                "SINGLE",
                                "values",
                                List.of("Black", "White", "Red")))
                .get("id")
                .asString();
        List<String> values = new java.util.ArrayList<>();
        for (JsonNode a : adminOk("GET", "/api/admin/v1/catalog/attributes", null)) {
            if (("chain_color_" + tag).equals(a.get("code").asString())) {
                a.get("values").forEach(v -> values.add(v.get("valueId").asString()));
            }
        }
        String fam = adminOk(
                        "POST",
                        "/api/admin/v1/product-library/families",
                        Map.of(
                                "categoryId",
                                parts[0],
                                "brandId",
                                parts[1],
                                "name",
                                "Mug " + tag,
                                "variantAttrIds",
                                List.of(color)))
                .get("id")
                .asString();
        String black =
                offer(fam, "MUGB", "Chainair Mug Black " + tag, 1, Map.of("attrId", color, "valueId", values.get(0)));
        String white =
                offer(fam, "MUGW", "Chainair Mug White " + tag, 1, Map.of("attrId", color, "valueId", values.get(1)));
        String red =
                offer(fam, "MUGR", "Chainair Mug Red " + tag, 1, Map.of("attrId", color, "valueId", values.get(2)));
        for (String o : List.of(black, white, red)) {
            adminOk("POST", "/api/admin/v1/prices/changes", priceChange(o, "20.00"));
            inbound(nj, o, 10);
            await().atMost(Duration.ofSeconds(20))
                    .untilAsserted(() -> assertThat(adminOk("GET", "/api/admin/v1/offers/" + o, null)
                                    .get("status")
                                    .asString())
                            .isEqualTo("ON_SHELF"));
        }
        String slip = "plat.packing_slip";
        Map<String, Object> optional =
                Map.of("options", List.of(Map.of("code", slip, "values", List.of("STANDARD", "GIFT"))));
        adminOk("PUT", "/api/admin/v1/tags/offers/" + black + "/attr-options", optional);
        adminOk("PUT", "/api/admin/v1/tags/offers/" + white + "/attr-options", optional);

        // 换规格：新规格同样支持的属性保留；不支持的移除并提示
        assertThat(buyer.post(
                                "/api/buyer/v1/cart/items",
                                "{\"offerId\":\"" + black + "\",\"quantity\":\"1\",\"extAttrs\":{\"" + slip
                                        + "\":\"GIFT\"}}")
                        .statusCode())
                .isEqualTo(200);
        String line = lampLineKey(body(buyer.get("/api/buyer/v1/cart")), black);
        JsonNode toWhite =
                cartAction("{\"type\":\"CHANGE_SKU\",\"lineKey\":\"" + line + "\",\"newOfferId\":\"" + white + "\"}");
        JsonNode whiteLine = lineOf(toWhite, white);
        assertThat(whiteLine.get("extAttrs").get(slip).asString()).isEqualTo("GIFT");
        assertThat(toWhite.get("messages").toString()).doesNotContain("ATTR_DROPPED");
        JsonNode toRed =
                cartAction("{\"type\":\"CHANGE_SKU\",\"lineKey\":\"" + line + "\",\"newOfferId\":\"" + red + "\"}");
        assertThat(lineOf(toRed, red).get("extAttrs")).isEmpty();
        assertThat(toRed.get("messages").toString()).contains("ATTR_DROPPED");
        // 没有可选属性的规格：没有编辑入口
        assertThat(component(toRed, "line:" + line).get("actions").toString()).doesNotContain("CHANGE_LINE_ATTRS");

        // 运营把属性改成必选：换到这个规格后行上要提示，不是到提交才拦
        adminOk(
                "PUT",
                "/api/admin/v1/tags/offers/" + white + "/attr-options",
                Map.of(
                        "options",
                        List.of(Map.of("code", slip, "values", List.of("STANDARD", "GIFT"), "required", true))));
        JsonNode back =
                cartAction("{\"type\":\"CHANGE_SKU\",\"lineKey\":\"" + line + "\",\"newOfferId\":\"" + white + "\"}");
        JsonNode needs = lineOf(back, white);
        assertThat(needs.get("unresolvedAttrs").toString()).as(needs.toString()).contains(slip);
        assertThat(needs.get("attrOptions").get(0).get("label").asString()).isEqualTo("Packing slip");
        assertThat(needs.get("attrOptions").get(0).get("required").asBoolean()).isTrue();
        assertThat(needs.get("attrOptions").get(0).get("values").toString())
                .contains("STANDARD")
                .contains("GIFT");
        assertThat(component(back, "line:" + line).get("actions").toString()).contains("CHANGE_LINE_ATTRS");

        // CONFIRM：阻断警告落在行上，提交条不可提交；提交仍是原错误码
        JsonNode session = fromCart(line);
        assertThat(session.get("messages").toString()).contains("ATTR_REQUIRED").contains("BLOCK");
        JsonNode bar = component(session, "submitBar").get("data");
        assertThat(bar.get("submittable").asBoolean()).isFalse();
        assertThat(bar.get("blockReason").asString()).contains("required options");
        JsonNode checkoutLine = component(session, "line:" + line);
        assertThat(checkoutLine.get("data").get("unresolvedAttrs").toString()).contains(slip);
        assertThat(checkoutLine.get("actions").toString()).contains("CHANGE_LINE_ATTRS");
        assertThat(submit(fromCart(line)).body()).contains("TRADE_EXT_ATTR_REQUIRED");

        // 结算页补选：只改会话，马上可提交
        JsonNode fixed = checkoutAttr(session, line, "GIFT", 200);
        assertThat(fixed.get("messages").toString()).doesNotContain("ATTR_REQUIRED");
        assertThat(component(fixed, "submitBar").get("data").get("submittable").asBoolean())
                .isTrue();
        assertThat(component(fixed, "line:" + line).get("data").get("unresolvedAttrs"))
                .isEmpty();
        assertThat(lineOf(body(buyer.get("/api/buyer/v1/cart")), white)
                        .get("unresolvedAttrs")
                        .toString())
                .contains(slip);

        // 购物车补选：行恢复正常
        JsonNode cartFixed = cartAction("{\"type\":\"CHANGE_LINE_ATTRS\",\"lineKey\":\"" + line + "\",\"extAttrs\":{\""
                + slip + "\":\"GIFT\"}}");
        assertThat(lineOf(cartFixed, white).get("unresolvedAttrs")).isEmpty();

        // 已选的值被运营撤下：同样提示，提交是 INVALID，可以改选
        adminOk(
                "PUT",
                "/api/admin/v1/tags/offers/" + white + "/attr-options",
                Map.of("options", List.of(Map.of("code", slip, "values", List.of("STANDARD"), "required", true))));
        JsonNode stale = body(buyer.get("/api/buyer/v1/cart"));
        assertThat(lineOf(stale, white).get("unresolvedAttrs").toString()).contains(slip);
        JsonNode staleSession = fromCart(line);
        assertThat(staleSession.get("messages").toString()).contains("ATTR_REQUIRED");
        assertThat(submit(fromCart(line)).body()).contains("TRADE_EXT_ATTR_INVALID");
        JsonNode reChosen = cartAction("{\"type\":\"CHANGE_LINE_ATTRS\",\"lineKey\":\"" + line + "\",\"extAttrs\":{\""
                + slip + "\":\"STANDARD\"}}");
        assertThat(lineOf(reChosen, white).get("unresolvedAttrs")).isEmpty();

        // 整个属性撤下：编辑入口还在（否则买家清不掉），提交空选择后恢复
        adminOk("PUT", "/api/admin/v1/tags/offers/" + white + "/attr-options", Map.of("options", List.of()));
        JsonNode gone = body(buyer.get("/api/buyer/v1/cart"));
        assertThat(lineOf(gone, white).get("attrOptions")).isEmpty();
        assertThat(lineOf(gone, white).get("unresolvedAttrs").toString()).contains(slip);
        assertThat(component(gone, "line:" + line).get("actions").toString()).contains("CHANGE_LINE_ATTRS");
        JsonNode cleared = cartAction("{\"type\":\"CHANGE_LINE_ATTRS\",\"lineKey\":\"" + line + "\",\"extAttrs\":{}}");
        assertThat(lineOf(cleared, white).get("unresolvedAttrs")).isEmpty();
        assertThat(lineOf(cleared, white).get("extAttrs")).isEmpty();
        cartAction("{\"type\":\"REMOVE\",\"lineKeys\":[\"" + line + "\"]}");
        assertNoStuckEventListeners();
    }

    /** 变更 iteration-5 #488：定义废弃后买家选的参数被丢弃要告诉买家；确认后才废弃的，提交退回确认页带提示，再提交成功，订单行没有这个参数。 */
    @Test
    @Order(10)
    void retiredAttrIsDroppedWithAChangesNotice() throws Exception {
        String code = "plat.f2_note";
        JsonNode def = adminOk(
                "POST",
                "/api/admin/v1/tags/definitions",
                Map.of(
                        "code",
                        code,
                        "kind",
                        "ATTRIBUTE",
                        "valueType",
                        "ENUM",
                        "enumValues",
                        List.of(Map.of("value", "X", "label", "X")),
                        "targets",
                        List.of("OFFER", "CART_ITEM", "ORDER_ITEM"),
                        "writableBy",
                        List.of("OPS", "BUYER"),
                        "buyerVisible",
                        true,
                        "propagate",
                        List.of("OFFER", "CART_ITEM", "ORDER_ITEM")));
        JsonNode active = adminOk(
                "POST",
                "/api/admin/v1/tags/definitions/" + code + "/activate",
                Map.of("expectedVersion", def.get("version").asInt()));
        Map<String, Object> options = Map.of("options", List.of(Map.of("code", code, "values", List.of("X"))));
        adminOk("PUT", "/api/admin/v1/tags/offers/" + offerA + "/attr-options", options);
        adminOk("PUT", "/api/admin/v1/tags/offers/" + offerB + "/attr-options", options);
        String attr = "\"extAttrs\":{\"" + code + "\":\"X\"}";
        assertThat(buyer.post(
                                "/api/buyer/v1/cart/items",
                                "{\"offerId\":\"" + offerA + "\",\"quantity\":\"1\"," + attr + "}")
                        .statusCode())
                .isEqualTo(200);
        assertThat(buyer.post(
                                "/api/buyer/v1/cart/items",
                                "{\"offerId\":\"" + offerB + "\",\"quantity\":\"1\"," + attr + "}")
                        .statusCode())
                .isEqualTo(200);
        JsonNode cart = body(buyer.get("/api/buyer/v1/cart"));
        String lineA = lampLineKey(cart, offerA);
        String lineB = lampLineKey(cart, offerB);

        // 确认时参数还有效：没有提示
        JsonNode page = fromCart(lineA);
        assertThat(page.toString()).doesNotContain("EXT_ATTR_DROPPED");

        adminOk(
                "POST",
                "/api/admin/v1/tags/definitions/" + code + "/deprecate",
                Map.of("expectedVersion", active.get("version").asInt()));

        // 确认后才废弃：提交不落单，退回带提示与新 token
        HttpResponse<String> rejected = submit(page);
        assertThat(rejected.statusCode()).as(rejected.body()).isEqualTo(409);
        assertThat(rejected.body())
                .contains("TRADE_PRICE_CHANGED")
                .contains("\"reasons\":[\"EXT_ATTR_DROPPED\"]")
                .contains("no longer available");
        // 重新计算：会话里已没有这个参数，不再提示（只提示一次），提交成功
        JsonNode again = body(
                buyer.get("/api/buyer/v1/checkout/sessions/" + page.get("sid").asString()));
        assertThat(again.toString()).doesNotContain("EXT_ATTR_DROPPED");
        HttpResponse<String> ok = submit(again);
        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(200);
        assertThat(jdbc.sql(
                                "SELECT COUNT(*) FROM order_item WHERE offer_id = ? AND JSON_CONTAINS_PATH(ext_attrs, 'one', ?)")
                        .params(Long.parseLong(offerA), "$.\"" + code + "\"")
                        .query(Integer.class)
                        .single())
                .isZero();

        // 建会话时已废弃：第一次计算就提示，直接提交成功
        JsonNode created = fromCart(lineB);
        assertThat(created.toString()).contains("EXT_ATTR_DROPPED").contains("no longer available");
        HttpResponse<String> okB = submit(created);
        assertThat(okB.statusCode()).as(okB.body()).isEqualTo(200);

        adminOk("PUT", "/api/admin/v1/tags/offers/" + offerA + "/attr-options", Map.of("options", List.of()));
        adminOk("PUT", "/api/admin/v1/tags/offers/" + offerB + "/attr-options", Map.of("options", List.of()));
        assertNoStuckEventListeners();
    }

    JsonNode cartAction(String action) throws Exception {
        JsonNode cart = body(buyer.get("/api/buyer/v1/cart"));
        return body(buyer.post(
                "/api/buyer/v1/cart/actions",
                "{\"expectVersion\":" + cart.get("version").asLong() + ",\"requestSeq\":"
                        + (cart.get("version").asLong() + 1) + ",\"actions\":[" + action + "]}"));
    }

    static JsonNode lineOf(JsonNode page, String offerId) {
        for (JsonNode c : page.get("components")) {
            if ("line".equals(c.get("type").asString())
                    && offerId.equals(c.get("data").get("offerId").asString())) {
                return c.get("data");
            }
        }
        throw new AssertionError("no line for " + offerId + " in " + page);
    }

    JsonNode fromCart(String lineKey) throws Exception {
        return body(buyer.post(
                "/api/buyer/v1/checkout/sessions",
                "{\"source\":\"FROM_CART\",\"cartItemIds\":[\"" + lineKey + "\"],\"addressId\":\"" + addressId
                        + "\"}"));
    }

    HttpResponse<String> submit(JsonNode page) throws Exception {
        return buyer.post(
                "/api/buyer/v1/checkout/sessions/" + page.get("sid").asString() + "/submit",
                "{\"expectVersion\":" + page.get("version").asLong() + ",\"submitToken\":\""
                        + component(page, "submitBar")
                                .get("data")
                                .get("submitToken")
                                .asString()
                        + "\",\"expectedPayAmount\":{\"amount\":\""
                        + component(page, "summary")
                                .get("data")
                                .get("payAmount")
                                .get("amount")
                                .asString()
                        + "\",\"currency\":\"USD\"},\"paymentMethod\":{\"methodType\":\"CARD\",\"confirmationRef\":\"ctoken_attrs\"}}");
    }

    // ---------------------------------------------------------------- 7b. 游客购物车合并保留买家参数（在 Order 10 停用参数之前）

    /**
     * 游客合并（变更 iteration-5 #504 ⑥ 补测，#784）：attr_key 参与行身份。游客购物车两行同商品（GIFT、STANDARD）登录后并入已有
     * GIFT 行的登录购物车：同参数行合并数量，不同参数行另起一行，参数原样保留；合并后游客购物车删除，再访问不重复合并。
     */
    @Test
    @Order(8)
    void guestCartMergeKeepsBuyerAttrsAsPartOfLineIdentity() throws Exception {
        assertThat(lampOffer).as("Order 7 建好的商品").isNotNull();
        // Order 7 收尾清空了选项，这里重新配上（结束时清掉）
        adminOk(
                "PUT",
                "/api/admin/v1/tags/offers/" + lampOffer + "/attr-options",
                Map.of("options", List.of(Map.of("code", "plat.packing_slip", "values", List.of("STANDARD", "GIFT")))));
        String email = "merge.attrs." + tag + "@example.test";
        Browser member = new Browser();
        String userId = login(member, email);
        HttpResponse<String> mine = member.post(
                "/api/buyer/v1/cart/items",
                "{\"offerId\":\"" + lampOffer + "\",\"quantity\":\"1\",\"extAttrs\":{\"plat.packing_slip\":\"GIFT\"}}");
        assertThat(mine.statusCode()).as(mine.body()).isEqualTo(200);

        Browser guest = new Browser();
        for (String slip : List.of("GIFT", "STANDARD")) {
            HttpResponse<String> r = guest.post(
                    "/api/buyer/v1/cart/items",
                    "{\"offerId\":\"" + lampOffer + "\",\"quantity\":\"1\",\"extAttrs\":{\"plat.packing_slip\":\""
                            + slip + "\"}}");
            assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        }
        assertThat(guest.cookie("SHOP_CART")).as("游客购物车令牌").isNotNull();

        login(guest, email);
        JsonNode merged = body(guest.get("/api/buyer/v1/cart"));
        assertThat(lineQty(merged, lampOffer, "GIFT")).isEqualTo("2");
        assertThat(lineQty(merged, lampOffer, "STANDARD")).isEqualTo("1");
        List<String> keys = jdbc.sql(
                        "SELECT attr_key FROM cart_item WHERE user_id = ? AND offer_id = ? ORDER BY attr_key")
                .param(Long.parseLong(userId))
                .param(Long.parseLong(lampOffer))
                .query(String.class)
                .list();
        assertThat(keys)
                .hasSize(2)
                .doesNotHaveDuplicates()
                .allSatisfy(k -> assertThat(k).hasSize(16));
        // 再访问不重复合并（游客购物车已删除）
        JsonNode again = body(guest.get("/api/buyer/v1/cart"));
        assertThat(lineQty(again, lampOffer, "GIFT")).isEqualTo("2");
        assertThat(lineQty(again, lampOffer, "STANDARD")).isEqualTo("1");
        adminOk("PUT", "/api/admin/v1/tags/offers/" + lampOffer + "/attr-options", Map.of("options", List.of()));
    }

    static String lineQty(JsonNode cart, String offerId, String slip) {
        String key = lampLineKeyWith(cart, offerId, slip);
        for (JsonNode c : cart.get("components")) {
            if ("line".equals(c.get("type").asString())
                    && key.equals(c.get("data").get("lineKey").asString())) {
                return new java.math.BigDecimal(c.get("data").get("quantity").asString())
                        .stripTrailingZeros()
                        .toPlainString();
            }
        }
        throw new AssertionError("no line " + key);
    }

    String lampAttrKey() {
        return jdbc.sql("SELECT attr_key FROM cart_item WHERE user_id = ? ORDER BY id DESC LIMIT 1")
                .param(Long.parseLong(buyerId))
                .query(String.class)
                .single();
    }

    static String lampLineKey(JsonNode cart, String offerId) {
        for (JsonNode c : cart.get("components")) {
            if ("line".equals(c.get("type").asString())
                    && offerId.equals(c.get("data").get("offerId").asString())) {
                return c.get("data").get("lineKey").asString();
            }
        }
        throw new AssertionError("no line for " + offerId);
    }

    static String lampLineKeyWith(JsonNode cart, String offerId, String slip) {
        for (JsonNode c : cart.get("components")) {
            if ("line".equals(c.get("type").asString())
                    && offerId.equals(c.get("data").get("offerId").asString())
                    && slip.equals(c.get("data")
                            .get("extAttrs")
                            .get("plat.packing_slip")
                            .asString())) {
                return c.get("data").get("lineKey").asString();
            }
        }
        throw new AssertionError("no line for " + offerId + " " + slip);
    }

    JsonNode checkoutAttr(JsonNode page, String lineKey, String slip, int expected) throws Exception {
        HttpResponse<String> r = buyer.post(
                "/api/buyer/v1/checkout/sessions/" + page.get("sid").asString() + "/actions",
                "{\"expectVersion\":" + page.get("version").asLong() + ",\"requestSeq\":"
                        + ((page.get("requestSeq") == null
                                        ? 0
                                        : page.get("requestSeq").asLong())
                                + 1)
                        + ",\"actions\":[{\"type\":\"CHANGE_LINE_ATTRS\",\"lineKey\":\"" + lineKey
                        + "\",\"extAttrs\":{\"plat.packing_slip\":\"" + slip + "\"}}]}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(expected);
        return expected == 200 ? body(r) : page;
    }

    /**
     * 会员标与测试标（变更 iteration-5 #1056）：测试商品对普通买家等同不存在，带测试标的会员能看能买；不与普通商品混单；订单自动带标、
     * 发货单先暂停；看板与销量不计；付款后才标的普通单从统计里冲出。
     */
    @Test
    @Order(11)
    void testGoodsAreOnlyForTaggedMembersAndTheirOrdersStayOutOfStatistics() throws Exception {
        String test = "plat.test";
        long offer = Long.parseLong(lampOffer);
        String familyId = column("SELECT family_id FROM offer WHERE id = ?", lampOffer);
        String productId = column("SELECT product_id FROM offer WHERE id = ?", lampOffer);
        String detail = "/api/buyer/v1/product-families/" + familyId;
        // 普通单：付款后计入销量与看板
        assertNoStuckEventListeners();
        long orders = reportOrders(0);
        BigDecimal sold = soldUnits(offer);
        String normal = buyNowAndPay(lampOffer, "normal");
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(reportOrders(0)).isEqualTo(orders + 1);
            assertThat(soldUnits(offer)).isEqualByComparingTo(sold.add(BigDecimal.ONE));
            assertThat(riskHolds(normal)).isNotEmpty().containsOnly(0);
        });

        // 付款后补标：两张表都冲出，发货单暂停，标不能再撤
        adminOk("POST", "/api/admin/v1/tags/entities/PARENT_ORDER/" + normal, Map.of("code", test));
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(reportOrders(0)).isEqualTo(orders);
            assertThat(reportOrders(1)).isEqualTo(1);
            assertThat(soldUnits(offer)).isEqualByComparingTo(sold);
            assertThat(riskHolds(normal)).isNotEmpty().containsOnly(1);
        });
        HttpResponse<String> locked =
                admin.send("DELETE", "/api/admin/v1/tags/entities/PARENT_ORDER/" + normal + "/" + test, null, true);
        assertThat(locked.body()).contains("TRADE_ORDER_TAG_NOT_ALLOWED");

        // 商品打标：没有会员标的买家（含未登录）看不到、买不了
        adminOk("POST", "/api/admin/v1/tags/entities/OFFER/" + lampOffer, Map.of("code", test));
        assertThat(new Browser().get(detail).statusCode()).isEqualTo(404);
        assertThat(buyer.get(detail).statusCode()).isEqualTo(404);
        assertThat(buyer.get(detail + "/route").statusCode()).isEqualTo(404);
        assertThat(body(buyer.get("/api/buyer/v1/catalog/product-cards?productIds=" + productId))
                        .get("items"))
                .isEmpty();
        HttpResponse<String> denied =
                buyer.post("/api/buyer/v1/cart/items", "{\"offerId\":\"" + lampOffer + "\",\"quantity\":\"1\"}");
        assertThat(denied.statusCode()).as(denied.body()).isNotEqualTo(200);

        // 会员打标后能看能买
        adminOk("POST", "/api/admin/v1/tags/entities/USER/" + buyerId, Map.of("code", test));
        JsonNode seen = body(buyer.get(detail));
        assertThat(seen.get("testProduct").asBoolean()).isTrue();
        assertThat(body(buyer.get(detail + "/route")).get("testProduct").asBoolean())
                .isTrue();
        assertThat(adminOk("GET", "/api/admin/v1/tags/instances?entityType=USER&code=" + test, null)
                        .get("items")
                        .get(0)
                        .get("entityId")
                        .asString())
                .isEqualTo(buyerId);

        // 与普通商品一起结算被拒
        HttpResponse<String> mixed = buyer.post(
                "/api/buyer/v1/checkout/sessions",
                "{\"source\":\"BUY_NOW\",\"addressId\":\"" + addressId + "\",\"buyNowLines\":[{\"offerId\":\""
                        + lampOffer + "\",\"quantity\":\"1\"},{\"offerId\":\"" + offerA + "\",\"quantity\":\"1\"}]}");
        assertThat(mixed.body()).contains("TRADE_TEST_ITEMS_MIXED");

        long before = reportOrders(0);
        BigDecimal soldBefore = soldUnits(offer);
        String parent = buyNowAndPay(lampOffer, "test");
        assertThat(column("SELECT tags FROM parent_order WHERE parent_order_no = ?", parent))
                .contains(test);
        assertThat(column("SELECT tags FROM trade_order WHERE parent_order_no = ?", parent))
                .contains(test);
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(reportOrders(1)).isEqualTo(2);
            assertThat(riskHolds(parent)).isNotEmpty().containsOnly(1);
        });
        assertThat(reportOrders(0)).isEqualTo(before);
        assertThat(soldUnits(offer)).isEqualByComparingTo(soldBefore);
        JsonNode listed = adminOk("POST", "/api/admin/v1/orders/search", Map.of("tag", test, "page", 1, "size", 20));
        assertThat(listed.get("total").asInt()).isEqualTo(2);
        assertThat(listed.get("items").get(0).get("tags").toString()).contains(test);
        // 下单时自动打的标不能撤
        assertThat(admin.send("DELETE", "/api/admin/v1/tags/entities/PARENT_ORDER/" + parent + "/" + test, null, true)
                        .body())
                .contains("TRADE_ORDER_TAG_NOT_ALLOWED");

        // 撤掉会员标立即看不到
        adminOk("DELETE", "/api/admin/v1/tags/entities/USER/" + buyerId + "/" + test, null);
        assertThat(buyer.get(detail).statusCode()).isEqualTo(404);
        adminOk("DELETE", "/api/admin/v1/tags/entities/OFFER/" + lampOffer + "/" + test, null);
        assertThat(buyer.get(detail).statusCode()).isEqualTo(200);
        assertNoStuckEventListeners();
    }

    String buyNowAndPay(String offerId, String key) throws Exception {
        HttpResponse<String> created = buyer.post(
                "/api/buyer/v1/checkout/sessions",
                "{\"source\":\"BUY_NOW\",\"addressId\":\"" + addressId + "\",\"buyNowLines\":[{\"offerId\":\"" + offerId
                        + "\",\"quantity\":\"1\"}]}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(200);
        String parent =
                submit(body(created), "ctoken_" + key).get("parentOrderNo").asString();
        long cents = total(parent).movePointRight(2).longValueExact();
        assertThat(webhook(succeeded("evt_" + key + "_" + tag, paymentIntentOf(parent), cents, "ch_" + key + "_" + tag))
                        .statusCode())
                .isEqualTo(200);
        return parent;
    }

    long reportOrders(int testOrder) {
        return jdbc.sql("SELECT COALESCE(SUM(paid_orders), 0) FROM report_daily_seller_category WHERE test_order = ?")
                .param(testOrder)
                .query(Long.class)
                .single();
    }

    BigDecimal soldUnits(long offerId) {
        return jdbc.sql("SELECT COALESCE(SUM(units_sold), 0) FROM offer_daily_sales WHERE offer_id = ?")
                .param(offerId)
                .query(BigDecimal.class)
                .single();
    }

    List<Integer> riskHolds(String parent) {
        return jdbc.sql("SELECT d.risk_hold FROM delivery_order d WHERE d.order_no IN"
                        + " (SELECT order_no FROM trade_order WHERE parent_order_no = ?)")
                .param(parent)
                .query(Integer.class)
                .list();
    }

    void assertNoStuckEventListeners() {
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(
                                jdbc.sql("SELECT listener_id FROM EVENT_PUBLICATION WHERE completion_date IS NULL"
                                                + " AND listener_id NOT LIKE 'com.yuanyuan.search.%'")
                                        .query(String.class)
                                        .list())
                        .isEmpty());
    }

    // ---------------------------------------------------------------- 工具：后台

    String family(String leaf, String brand, String name) throws Exception {
        return adminOk(
                        "POST",
                        "/api/admin/v1/product-library/families",
                        Map.of(
                                "categoryId",
                                leaf,
                                "brandId",
                                brand,
                                "name",
                                name + " " + tag,
                                "variantAttrIds",
                                List.of()))
                .get("id")
                .asString();
    }

    String offer(String family, String sku, String title, int weightLb) throws Exception {
        return offer(family, sku, title, weightLb, null);
    }

    String offer(String family, String sku, String title, int weightLb, Map<String, Object> variant) throws Exception {
        Map<String, Object> product = new HashMap<>();
        product.put("requestId", "chain-" + tag + "-" + sku);
        product.put("familyId", family);
        product.put("type", "GOODS");
        product.put("modelNumber", "CHN-" + tag + "-" + sku);
        product.put("title", title);
        product.put("variantAttrs", variant == null ? List.of() : List.of(variant));
        product.put("attrs", List.of());
        product.put("weightLb", weightLb);
        product.put("mainImage", "http://localhost:9100/shop-media/product/" + sku + ".jpg");
        String productId = adminOk("POST", "/api/admin/v1/product-library/products", product)
                .get("productId")
                .asString();
        Map<String, Object> offer = new HashMap<>();
        offer.put("sellerSku", "CHN-" + tag + "-" + sku);
        offer.put("productId", productId);
        offer.put("fulfillmentType", "PHYSICAL");
        offer.put(
                "returnPolicy",
                Map.of("returnable", true, "returnDays", 30, "buyerPaysReturnShipping", false, "policyVersion", "v1"));
        offer.put("publishIntent", true);
        String offerId =
                adminOk("POST", "/api/admin/v1/offers", offer).get("offerId").asString();
        // 库存监听 OfferChanged 在默认仓建 0 库存行后才能在其他仓首次入库
        await().atMost(Duration.ofSeconds(20))
                .until(() -> jdbc.sql("SELECT COUNT(*) FROM stock WHERE offer_id = ?")
                                .param(Long.parseLong(offerId))
                                .query(Long.class)
                                .single()
                        > 0);
        adminOk("POST", "/api/admin/v1/product-reviews/offers/" + offerId + "/content-review", Map.of("approve", true));
        return offerId;
    }

    static Map<String, Object> priceChange(String offerId, String amount) {
        return Map.of(
                "requestId",
                UUID.randomUUID().toString(),
                "reason",
                "chain",
                "items",
                List.of(Map.of(
                        "offerId", offerId, "type", "REGULAR", "amount", Map.of("amount", amount, "currency", "USD"))));
    }

    long createWarehouse(String code, String name, String state, String city, String zip, String tz) throws Exception {
        JsonNode r = adminOk(
                "POST",
                "/api/admin/v1/inventory/warehouses",
                json.readTree("{\"code\":\"" + code + "\",\"name\":\"" + name
                        + "\",\"type\":\"SELF_OPERATED\",\"operatorType\":\"PLATFORM\",\"line1\":\"1 Main St\",\"city\":\""
                        + city + "\",\"state\":\"" + state + "\",\"postalCode\":\"" + zip + "\",\"timezone\":\"" + tz
                        + "\",\"cutoffTime\":\"14:00\",\"handlingDays\":1,\"capabilities\":[],\"priority\":100}"));
        return Long.parseLong(r.get("warehouseId").asString());
    }

    void inbound(long warehouseId, String offerId, int qty) throws Exception {
        String no = adminOk(
                        "POST",
                        "/api/admin/v1/inventory/adjustments",
                        Map.of(
                                "requestId", UUID.randomUUID().toString(),
                                "warehouseId", String.valueOf(warehouseId),
                                "type", "INBOUND",
                                "supplierName", "Chain Supplier",
                                "lines",
                                        List.of(Map.of(
                                                "offerId",
                                                offerId,
                                                "quantity",
                                                String.valueOf(qty),
                                                "unitCost",
                                                "50.00"))))
                .get("adjustmentNo")
                .asString();
        adminOk("POST", "/api/admin/v1/inventory/adjustments/" + no + "/confirm", null);
    }

    JsonNode journals(String bizNo) throws Exception {
        return adminOk("GET", "/api/admin/v1/settlement/ledger/journals?bizType=PAY&bizNo=" + bizNo, null);
    }

    static BigDecimal posting(JsonNode journal, String account, String direction) {
        BigDecimal sum = BigDecimal.ZERO;
        for (JsonNode p : journal.get("postings")) {
            if (p.get("accountCode").asString().equals(account)
                    && p.get("direction").asString().equals(direction)) {
                sum = sum.add(new BigDecimal(p.get("amount").get("amount").asString()));
            }
        }
        return sum;
    }

    static void assertBalanced(JsonNode journal) {
        BigDecimal d = BigDecimal.ZERO;
        BigDecimal c = BigDecimal.ZERO;
        for (JsonNode p : journal.get("postings")) {
            BigDecimal a = new BigDecimal(p.get("amount").get("amount").asString());
            if ("D".equals(p.get("direction").asString())) {
                d = d.add(a);
            } else {
                c = c.add(a);
            }
        }
        assertThat(d).as("借贷平衡 " + journal.get("bizNo").asString()).isEqualByComparingTo(c);
    }

    void adminLogin(Browser b) throws Exception {
        JsonNode first = body(b.post(
                "/api/admin/v1/auth/login",
                "{\"email\":\"admin@example.test\",\"password\":\"Test-Admin-Password-1\"}"));
        HttpResponse<String> enrolled = b.post(
                "/api/admin/v1/auth/mfa/enroll",
                "{\"enrollToken\":\"" + first.get("enrollToken").asString() + "\",\"totp\":\""
                        + AccountFlowIntegrationTest.totp(
                                first.get("totpSecret").asString(), 0) + "\"}");
        assertThat(enrolled.statusCode()).as(enrolled.body()).isEqualTo(200);
    }

    JsonNode adminOk(String method, String path, Object payload) throws Exception {
        String text = payload == null ? null : json.writeValueAsString(payload);
        HttpResponse<String> r = admin.send(method, path, text, !"GET".equals(method));
        assertThat(r.statusCode()).as(method + " " + path + " → " + r.body()).isBetween(200, 299);
        return r.body().isEmpty() ? null : json.readTree(r.body());
    }

    /** 运行参数热调：写 sys_config 后让本实例立即生效（其他实例最迟 30 秒）。 */
    void setConfig(String key, String value, String type) {
        jdbc.sql("INSERT INTO sys_config (config_key, config_value, value_type, created_at, updated_at)"
                        + " VALUES (?, ?, ?, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))"
                        + " ON DUPLICATE KEY UPDATE config_value = VALUES(config_value), updated_at = UTC_TIMESTAMP(3)")
                .params(key, value, type)
                .update();
        sysConfig.invalidate();
    }

    /**
     * 执行真实的付款超时关单任务（trade.pay-timeout-close）：任务只在 worker 角色装配，这里按同一类与依赖创建实例后调用其入口
     * （不经 ShedLock 代理），返回本轮关闭的父单数。
     */
    int runPayTimeoutJob() throws Exception {
        Class<?> type = Class.forName("com.yuanyuan.trade.application.order.PayTimeoutCloseJob");
        Object job = TestJobs.create(ctx, type);
        Method scan = type.getDeclaredMethod("scan");
        scan.setAccessible(true);
        Method run = type.getDeclaredMethod("run");
        run.setAccessible(true);
        int closed = (int) scan.invoke(job);
        run.invoke(job); // 入口（含心跳）再跑一轮：已关的父单条件更新不再生效
        return closed;
    }

    // ---------------------------------------------------------------- 工具：买家

    String login(Browser b, String email) throws Exception {
        HttpResponse<String> sent = b.post("/api/buyer/v1/auth/otp/send", "{\"email\":\"" + email + "\"}");
        assertThat(sent.statusCode()).as(sent.body()).isEqualTo(200);
        String challengeId = body(sent).get("challengeId").asString();
        String code = await().atMost(Duration.ofSeconds(20))
                .until(
                        () -> mails(email).stream()
                                .map(m -> {
                                    Matcher mm = Pattern.compile("(\\d{6})").matcher(m.subject());
                                    return mm.find() ? mm.group(1) : null;
                                })
                                .filter(c -> c != null)
                                .findFirst()
                                .orElse(null),
                        c -> c != null);
        HttpResponse<String> verified = b.post(
                "/api/buyer/v1/auth/otp/verify",
                "{\"challengeId\":\"" + challengeId + "\",\"email\":\"" + email + "\",\"code\":\"" + code + "\"}");
        assertThat(verified.statusCode()).as(verified.body()).isEqualTo(200);
        return body(verified).get("userId").asString();
    }

    String createAddress(Browser b, String state, String zip, String city) throws Exception {
        HttpResponse<String> r = b.post(
                "/api/buyer/v1/addresses",
                "{\"address\":{\"receiverName\":\"Chain Buyer\",\"phone\":\"+13035550100\",\"country\":\"US\",\"region\":\""
                        + state + "\",\"city\":\"" + city + "\",\"line1\":\"1600 Glenarm Pl\",\"postalCode\":\"" + zip
                        + "\"},\"verified\":false}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(201);
        return body(r).get("id").asString();
    }

    void add(String offerId, int qty) throws Exception {
        HttpResponse<String> r = buyer.post(
                "/api/buyer/v1/cart/items", "{\"offerId\":\"" + offerId + "\",\"quantity\":\"" + qty + "\"}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
    }

    JsonNode checkoutFromCart() throws Exception {
        JsonNode cart = body(buyer.get("/api/buyer/v1/cart"));
        List<String> ids = new ArrayList<>();
        cart.get("components").forEach(c -> {
            if ("line".equals(c.get("type").asString())) {
                ids.add("\"" + c.get("data").get("cartItemId").asString() + "\"");
            }
        });
        assertThat(ids).hasSize(2);
        HttpResponse<String> created = buyer.post(
                "/api/buyer/v1/checkout/sessions",
                "{\"source\":\"FROM_CART\",\"cartItemIds\":[" + String.join(",", ids) + "],\"addressId\":\"" + addressId
                        + "\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(200);
        return body(created);
    }

    JsonNode submit(JsonNode page, String confirmationToken) throws Exception {
        String sid = page.get("sid").asString();
        String token =
                component(page, "submitBar").get("data").get("submitToken").asString();
        String pay = component(page, "summary")
                .get("data")
                .get("payAmount")
                .get("amount")
                .asString();
        HttpResponse<String> r = buyer.post(
                "/api/buyer/v1/checkout/sessions/" + sid + "/submit",
                "{\"expectVersion\":" + page.get("version").asLong() + ",\"submitToken\":\"" + token
                        + "\",\"expectedPayAmount\":{\"amount\":\"" + pay + "\",\"currency\":\"USD\"},"
                        + "\"paymentMethod\":{\"methodType\":\"CARD\",\"confirmationRef\":\"" + confirmationToken
                        + "\"}}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        return body(r);
    }

    // ---------------------------------------------------------------- 工具：Stripe webhook（录制样本形态，用 webhook 密钥自签）

    String paymentIntentOf(String parent) {
        return jdbc.sql("SELECT t.channel_payment_id FROM pay_transaction t JOIN pay_order o ON o.pay_no = t.pay_no"
                        + " WHERE o.parent_order_no = ? ORDER BY t.attempt_no DESC LIMIT 1")
                .param(parent)
                .query(String.class)
                .single();
    }

    static String succeeded(String id, String pi, long amount, String charge) {
        return "{\"id\":\"" + id + "\",\"object\":\"event\",\"api_version\":\"2026-09-30.preview\","
                + "\"type\":\"payment_intent.succeeded\",\"created\":"
                + Instant.now().getEpochSecond()
                + ",\"data\":{\"object\":{\"id\":\"" + pi + "\",\"object\":\"payment_intent\",\"amount\":" + amount
                + ",\"amount_received\":" + amount
                + ",\"currency\":\"usd\",\"status\":\"succeeded\",\"latest_charge\":\""
                + charge + "\",\"metadata\":{}}}}";
    }

    HttpResponse<String> webhook(String payload) throws Exception {
        long ts = Instant.now().getEpochSecond();
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String sig = HexFormat.of().formatHex(mac.doFinal((ts + "." + payload).getBytes(StandardCharsets.UTF_8)));
        return HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/webhooks/stripe"))
                                .header("Content-Type", "application/json")
                                .header("Stripe-Signature", "t=" + ts + ",v1=" + sig)
                                .POST(HttpRequest.BodyPublishers.ofString(payload))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
    }

    // ---------------------------------------------------------------- 工具：Mailpit

    record Mail(String id, String subject) {}

    List<Mail> mails(String to) throws Exception {
        String q = URLEncoder.encode("to:\"" + to + "\"", StandardCharsets.UTF_8);
        HttpResponse<String> r = HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(mailpit("/api/v1/search?query=" + q))
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        List<Mail> out = new ArrayList<>();
        for (JsonNode m : json.readTree(r.body()).path("messages")) {
            out.add(new Mail(m.get("ID").asString(), m.get("Subject").asString()));
        }
        return out;
    }

    String mailText(String id) throws Exception {
        HttpResponse<String> r = HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(mailpit("/api/v1/message/" + id))
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        return json.readTree(r.body()).get("Text").asString();
    }

    static URI mailpit(String path) {
        return URI.create("http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025) + path);
    }

    // ---------------------------------------------------------------- 工具：通用

    BigDecimal stock(String offerId, long warehouseId, String col) {
        return jdbc.sql("SELECT " + col + " FROM stock WHERE offer_id = ? AND warehouse_id = ?")
                .params(Long.parseLong(offerId), warehouseId)
                .query(BigDecimal.class)
                .single();
    }

    BigDecimal total(String parent) {
        return jdbc.sql("SELECT total_pay_amount FROM parent_order WHERE parent_order_no = ?")
                .param(parent)
                .query(BigDecimal.class)
                .single();
    }

    String column(String sql, String param) {
        return jdbc.sql(sql).param(param).query(String.class).single();
    }

    LocalDateTime dbTime(String sql, String param) {
        return jdbc.sql(sql).param(param).query(LocalDateTime.class).single();
    }

    static BigDecimal dec(Map<String, Object> row, String col) {
        return (BigDecimal) row.get(col);
    }

    static BigDecimal money(JsonNode data, String field) {
        JsonNode m = data.get(field);
        return m == null || m.isNull()
                ? BigDecimal.ZERO
                : new BigDecimal(m.get("amount").asString());
    }

    static JsonNode component(JsonNode page, String id) {
        JsonNode c = page.get("components").get(id);
        assertThat(c).as("component " + id).isNotNull();
        return c;
    }

    JsonNode body(HttpResponse<String> r) {
        return json.readTree(r.body());
    }

    /** 一个浏览器：独立 Cookie 存储，自动带 XSRF 请求头。 */
    class Browser {
        final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        final HttpClient http = HttpClient.newBuilder()
                .cookieHandler(cookies)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

        HttpResponse<String> get(String path) throws Exception {
            return send("GET", path, null, false);
        }

        HttpResponse<String> post(String path, String body) throws Exception {
            return send("POST", path, body, true);
        }

        HttpResponse<String> send(String method, String path, String body, boolean withCsrf) throws Exception {
            if (cookie("XSRF-TOKEN") == null) {
                http.send(
                        HttpRequest.newBuilder(uri("/api/buyer/v1/auth/providers"))
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
                http.send(
                        HttpRequest.newBuilder(uri("/api/admin/v1/session"))
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
            }
            HttpRequest.Builder b = HttpRequest.newBuilder(uri(path))
                    .header("Content-Type", "application/json")
                    .header("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_5) Chrome/130.0 Safari/537.36")
                    .method(
                            method,
                            body == null
                                    ? HttpRequest.BodyPublishers.noBody()
                                    : HttpRequest.BodyPublishers.ofString(body));
            if (withCsrf) {
                b.header("X-XSRF-TOKEN", cookie("XSRF-TOKEN"));
            }
            return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        }

        String cookie(String name) {
            return cookies.getCookieStore().getCookies().stream()
                    .filter(c -> c.getName().equals(name) && !c.getValue().isEmpty())
                    .map(java.net.HttpCookie::getValue)
                    .findFirst()
                    .orElse(null);
        }

        URI uri(String path) {
            return URI.create("http://localhost:" + port + path);
        }
    }
}
