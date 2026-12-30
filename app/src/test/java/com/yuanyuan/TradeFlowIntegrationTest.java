package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.channel.messaging.api.OutboundMessage;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.events.payment.PaySucceeded;
import com.yuanyuan.events.payment.RefundSucceeded;
import com.yuanyuan.events.trade.CartItemAdded;
import com.yuanyuan.events.trade.OrderClosed;
import com.yuanyuan.events.trade.OrderCreated;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.events.trade.PaidAfterClosed;
import com.yuanyuan.events.trade.SubmitAborted;
import com.yuanyuan.payment.api.CloseOutcome;
import com.yuanyuan.trade.api.CloseReason;
import com.yuanyuan.trade.api.OperatorType;
import com.yuanyuan.trade.application.order.OrderCloseService;
import java.math.BigDecimal;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 切片 4 交易主链路端到端（MySQL + Redis 容器，真实 HTTP + Cookie）：游客加购 → 登录合并 → 购物车操作 → 结算会话（改地址、改配送方式、版本冲突）
 * → 提交并付款（库存预占、限购计数、幂等）→ PaySucceeded → 已支付、库存扣减、OrderPaid、订单确认邮件按父单聚合、税务提交；多仓拆单；
 * 价格变化提示；超时关单释放库存；关单与到账竞态（PaidAfterClosed、退款账本）；限购阻断；订单列表与详情（只能看自己的）；管理后台订单查询与限购设置。
 * 商品与价格用 {@link TradeTestCatalog} 内存替身；库存为真实单仓实现（多仓用开关模拟）；运费、税、营销、支付用本类以 @Primary 注册的 {@link TradeTestDoubles}；计价引擎与风控为真实实现。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            // 邮件路由到本类注册的捕获供应商（消息渠道 SPI，变更 iteration-4 #220）
            "shop.messaging.routes.email=capture"
        })
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class TradeFlowIntegrationTest {

    static final long OFFER_A = 7001L;
    static final long OFFER_A2 = 7002L; // A 的同款另一规格
    static final long OFFER_B = 7101L;
    static final long OFFER_LIMITED = 7201L;
    static final long OFFER_GIFT = 7301L;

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
        AccountFlowIntegrationTest.CapturingEmailSender capturingEmailSender() {
            return new AccountFlowIntegrationTest.CapturingEmailSender();
        }

        /** 同时替代 OfferInternalApi、PriceQueryApi、ProductBuyerApi（一个 Bean 实现三个接口）。 */
        @Bean
        @Primary
        TradeTestCatalog.Catalog tradeCatalog() {
            return new TradeTestCatalog.Catalog();
        }

        @Bean
        @Primary
        TradeTestCatalog.SwitchableStock switchableStock(ApplicationContext ctx) {
            return new TradeTestCatalog.SwitchableStock(ctx);
        }

        // 运费、营销、税、支付用本测试自己的可控替身（@Primary：合并后真实实现到位也照用替身）
        @Bean
        @Primary
        TradeTestDoubles.StubFulfillment testFulfillment() {
            return new TradeTestDoubles.StubFulfillment();
        }

        @Bean
        @Primary
        TradeTestDoubles.StubPromotion testPromotion() {
            return new TradeTestDoubles.StubPromotion();
        }

        @Bean
        @Primary
        TradeTestDoubles.StubTax testTax() {
            return new TradeTestDoubles.StubTax();
        }

        @Bean
        @Primary
        TradeTestDoubles.StubPayment testPayment(com.yuanyuan.common.paytoken.PayTokenSigner signer) {
            return new TradeTestDoubles.StubPayment(signer);
        }

        @Bean
        TradeEvents tradeEvents() {
            return new TradeEvents();
        }
    }

    /** 记录交易发出的事件（发布时同步收到）。 */
    static class TradeEvents {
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
        public void on(PaidAfterClosed e) {
            received.add(e);
        }

        @RecordedAfterCommit
        public void on(SubmitAborted e) {
            received.add(e);
        }

        @RecordedAfterCommit
        public void on(CartItemAdded e) {
            received.add(e);
        }

        @RecordedAfterCommit
        public void on(com.yuanyuan.events.trade.OrderCancelRequested e) {
            received.add(e);
        }

        @RecordedAfterCommit
        public void on(com.yuanyuan.events.trade.OrderAddressChanged e) {
            received.add(e);
        }

        @RecordedAfterCommit
        public void on(com.yuanyuan.events.trade.OrderAdjustmentRefunded e) {
            received.add(e);
        }

        @RecordedAfterCommit
        public void on(com.yuanyuan.events.trade.OrderCompleted e) {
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
    ApplicationEventPublisher publisher;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    com.yuanyuan.common.cache.LocalCacheInvalidation cacheInvalidation;

    @Autowired
    AccountFlowIntegrationTest.CapturingEmailSender mail;

    @Autowired
    TradeTestCatalog.Catalog catalog;

    @Autowired
    TradeTestCatalog.SwitchableStock stock;

    @Autowired
    TradeTestDoubles.StubPayment payment;

    @Autowired
    TradeTestDoubles.StubTax tax;

    @Autowired
    TradeTestDoubles.StubFulfillment fulfillment;

    @Autowired
    TradeEvents events;

    @Autowired
    OrderCloseService closer;

    @Autowired
    TradeTestDoubles.StubPromotion promotion;

    @Autowired
    com.yuanyuan.trade.api.PriceCalcApi priceCalc;

    @Autowired
    com.yuanyuan.trade.api.SellerOrderApi sellerOrders;

    @Autowired
    org.springframework.data.redis.core.StringRedisTemplate redis;

    final JsonMapper json = JsonMapper.builder().build();
    Browser buyer;
    String buyerId;
    String addressId;
    String caAddressId;

    @BeforeAll
    void seed() {
        catalog.put(new TradeTestCatalog.Item(OFFER_A, 8001L, 9001L, "Air Purifier", "129.00", "White"));
        catalog.put(new TradeTestCatalog.Item(OFFER_A2, 8002L, 9001L, "Air Purifier", "139.00", "Black"));
        catalog.put(new TradeTestCatalog.Item(OFFER_B, 8101L, 9101L, "HEPA Filter", "19.99", "Standard"));
        catalog.put(new TradeTestCatalog.Item(OFFER_LIMITED, 8201L, 9201L, "Limited Kettle", "49.00", "Red"));
        catalog.put(new TradeTestCatalog.Item(OFFER_GIFT, 8301L, 9301L, "Travel Mug", "5.00", "Blue"));
        for (long offer : List.of(OFFER_A, OFFER_A2, OFFER_B, OFFER_LIMITED, OFFER_GIFT)) {
            jdbc.sql(
                            "INSERT INTO stock (id, seller_id, offer_id, product_id, warehouse_id, available, locked, committed, defective, safety_stock,"
                                    + " in_stock, version, created_at, updated_at) VALUES (?, 1, ?, ?, 1, 100, 0, 0, 0, 0, 1, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                    .params(offer + 50_000, offer, offer + 1000)
                    .update();
        }
        jdbc.sql(
                        "INSERT INTO sys_config (config_key, config_value, value_type, created_at, updated_at) VALUES ('trade.unpaid-quota', '50', 'INT',"
                                + " UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)) ON DUPLICATE KEY UPDATE config_value = '50'")
                .update();
    }

    // ---------------------------------------------------------------- 购物车

    @Test
    @Order(1)
    void guestCartMergesIntoBuyerCartOnLogin() throws Exception {
        buyer = new Browser();
        HttpResponse<String> added =
                buyer.post("/api/buyer/v1/cart/items", "{\"offerId\":\"" + OFFER_A + "\",\"quantity\":\"2\"}");
        assertThat(added.statusCode()).as(added.body()).isEqualTo(200);
        assertThat(buyer.cookie("SHOP_CART")).isNotNull();
        JsonNode page = body(added);
        assertThat(page.get("pageCode").asString()).isEqualTo("CART");
        JsonNode line = line(page, 0);
        assertThat(line.get("data").get("quantity").asString()).isEqualTo("2");
        assertThat(page.get("components")
                        .get("summary")
                        .get("data")
                        .get("itemAmount")
                        .get("amount")
                        .asString())
                .isEqualTo("258.00");

        // 游客加购不发 CartItemAdded
        assertThat(events.of(CartItemAdded.class)).isEmpty();
        // 游客不能结算
        assertThat(buyer.post(
                                "/api/buyer/v1/checkout/sessions",
                                "{\"source\":\"BUY_NOW\",\"buyNowLines\":[{\"offerId\":\"" + OFFER_A + "\"}]}")
                        .statusCode())
                .isEqualTo(401);

        buyerId = login(buyer, "Trade.Buyer@Example.test");
        JsonNode merged = body(buyer.get("/api/buyer/v1/cart"));
        assertThat(lines(merged)).hasSize(1);
        assertThat(line(merged, 0).get("data").get("quantity").asString()).isEqualTo("2");
        assertThat(line(merged, 0).get("data").get("cartItemId").asString()).isNotEqualTo("0");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM cart_item WHERE user_id = ?")
                        .param(Long.parseLong(buyerId))
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        // 角标为件数：一行数量 2 记 2
        assertThat(body(buyer.get("/api/buyer/v1/cart/count")).get("count").asInt())
                .isEqualTo(2);
    }

    @Test
    @Order(2)
    void cartActionsCapAdjustAndSetFields() throws Exception {
        HttpResponse<String> addB =
                buyer.post("/api/buyer/v1/cart/items", "{\"offerId\":\"" + OFFER_B + "\",\"quantity\":\"1\"}");
        assertThat(addB.statusCode()).as(addB.body()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(10))
                .until(() -> !events.of(CartItemAdded.class).isEmpty());
        JsonNode page = body(addB);
        long version = page.get("version").asLong();
        String lineA = lineKeyOf(page, OFFER_A);
        String lineB = lineKeyOf(page, OFFER_B);

        // 超过单笔默认限购（全站 10 件）按上限截断
        JsonNode capped = body(buyer.post(
                "/api/buyer/v1/cart/actions",
                "{\"expectVersion\":" + version + ",\"requestSeq\":3,\"actions\":["
                        + "{\"type\":\"CHANGE_QTY\",\"lineKey\":\"" + lineA + "\",\"quantity\":\"25\"},"
                        + "{\"type\":\"SET_FIELD\",\"path\":\"cartAttrs.plat.gift_message\",\"value\":\"Happy birthday\"},"
                        + "{\"type\":\"UNSELECT\",\"lineKeys\":[\"" + lineB + "\"]}]}"));
        assertThat(capped.get("requestSeq").asLong()).isEqualTo(3);
        assertThat(capped.get("version").asLong()).isGreaterThan(version);
        assertThat(component(capped, "line:" + lineA)
                        .get("data")
                        .get("quantity")
                        .asString())
                .isEqualTo("10");
        assertThat(capped.get("messages").toString()).contains("QTY_CAPPED_LIMIT");
        assertThat(component(capped, "field:giftMessage")
                        .get("data")
                        .get("value")
                        .asString())
                .isEqualTo("Happy birthday");
        // 已勾选件数：A 行截断到 10 件，B 行已取消勾选
        assertThat(component(capped, "summary").get("data").get("selectedCount").asInt())
                .isEqualTo(10);

        // 版本落后不报错，按最新数据执行；换规格（同款）
        JsonNode sku = body(buyer.post(
                "/api/buyer/v1/cart/actions",
                "{\"expectVersion\":0,\"requestSeq\":4,\"actions\":["
                        + "{\"type\":\"CHANGE_QTY\",\"lineKey\":\"" + lineA + "\",\"quantity\":\"1\"},"
                        + "{\"type\":\"CHANGE_SKU\",\"lineKey\":\"" + lineA + "\",\"newOfferId\":\"" + OFFER_A2 + "\"},"
                        + "{\"type\":\"SELECT\",\"lineKeys\":[\"" + lineB + "\"]}]}"));
        assertThat(component(sku, "line:" + lineA).get("data").get("offerId").asString())
                .isEqualTo(String.valueOf(OFFER_A2));
        JsonNode options = body(buyer.get("/api/buyer/v1/cart/lines/" + lineA + "/spec-options"));
        assertThat(options.get("options")).hasSize(2);

        // 未知操作与不支持的操作
        assertThat(buyer.post("/api/buyer/v1/cart/actions", "{\"expectVersion\":0,\"actions\":[{\"type\":\"NOPE\"}]}")
                        .statusCode())
                .isEqualTo(400);
        assertThat(buyer.post(
                                "/api/buyer/v1/cart/actions",
                                "{\"expectVersion\":0,\"actions\":[{\"type\":\"CHANGE_SERVICES\",\"lineKey\":\"" + lineA
                                        + "\",\"serviceOfferIds\":[\"1\"]}]}")
                        .statusCode())
                .isEqualTo(200);
        // 换回 A，供后续结算
        body(buyer.post(
                "/api/buyer/v1/cart/actions",
                "{\"expectVersion\":0,\"actions\":[{\"type\":\"CHANGE_SKU\",\"lineKey\":\"" + lineA
                        + "\",\"newOfferId\":\"" + OFFER_A + "\"}]}"));
    }

    // ---------------------------------------------------------------- 结算与提交

    @Test
    @Order(3)
    void checkoutSessionAddressShippingAndConflict() throws Exception {
        addressId = createAddress(buyer, "TX", "73301", "Austin");
        caAddressId = createAddress(buyer, "CA", "94105", "San Francisco");
        JsonNode cart = body(buyer.get("/api/buyer/v1/cart"));
        List<String> cartItemIds = new ArrayList<>();
        for (JsonNode l : lines(cart)) {
            cartItemIds.add("\"" + l.get("data").get("cartItemId").asString() + "\"");
        }
        HttpResponse<String> created = buyer.post(
                "/api/buyer/v1/checkout/sessions",
                "{\"source\":\"FROM_CART\",\"cartItemIds\":[" + String.join(",", cartItemIds) + "],\"addressId\":\""
                        + addressId + "\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(200);
        JsonNode page = body(created);
        String sid = page.get("sid").asString();
        assertThat(page.get("pageCode").asString()).isEqualTo("CHECKOUT");
        String group = groupKey(page);
        JsonNode summary = component(page, "summary").get("data");
        // 129.00 + 19.99 = 148.99；运费 5.99；税按行与运费分别舍入：9.35 + 1.45 + 0.43 = 11.23
        assertThat(summary.get("itemAmount").get("amount").asString()).isEqualTo("148.99");
        assertThat(summary.get("freight").get("amount").asString()).isEqualTo("5.99");
        assertThat(summary.get("tax").get("amount").asString()).isEqualTo("11.23");
        assertThat(summary.get("payAmount").get("amount").asString()).isEqualTo("166.21");
        assertThat(component(page, "group:" + group)
                        .get("data")
                        .get("warehouseDisplayName")
                        .asString())
                .isEqualTo("Ships from CA");
        long version = page.get("version").asLong();

        // 改配送方式（加急）+ 礼物留言：运费变化提示
        JsonNode changed = body(
                buyer.post(
                        "/api/buyer/v1/checkout/sessions/" + sid + "/actions",
                        "{\"expectVersion\":" + version
                                + ",\"requestSeq\":2,\"actions\":[{\"type\":\"SET_SHIPPING\",\"groupKey\":\"" + group
                                + "\",\"method\":\"EXPEDITED\"},"
                                + "{\"type\":\"SET_FIELD\",\"path\":\"orderAttrs.plat.gift_message\",\"value\":\"For you\"}]}"));
        assertThat(changed.get("version").asLong()).isEqualTo(version + 1);
        assertThat(component(changed, "shipping:" + group)
                        .get("data")
                        .get("freight")
                        .get("amount")
                        .asString())
                .isEqualTo("14.99");
        assertThat(changed.get("messages").toString()).contains("FREIGHT_CHANGED");

        // 版本冲突：409 + 最新组件树
        HttpResponse<String> conflict = buyer.post(
                "/api/buyer/v1/checkout/sessions/" + sid + "/actions",
                "{\"expectVersion\":" + version + ",\"actions\":[{\"type\":\"SET_SHIPPING\",\"groupKey\":\"" + group
                        + "\",\"method\":\"STANDARD\"}]}");
        assertThat(conflict.statusCode()).isEqualTo(409);
        assertThat(body(conflict).get("code").asString()).isEqualTo("CHECKOUT_VERSION_CONFLICT");
        assertThat(body(conflict).get("details").get("latest").get("version").asLong())
                .isEqualTo(version + 1);

        // 不支持与无效的操作：会话保持原样
        HttpResponse<String> unsupported = buyer.post(
                "/api/buyer/v1/checkout/sessions/" + sid + "/actions",
                "{\"expectVersion\":" + (version + 1)
                        + ",\"actions\":[{\"type\":\"SELECT_GIFT\",\"promotionId\":\"1\",\"giftOfferIds\":[\"2\"]}]}");
        assertThat(body(unsupported).get("code").asString()).isEqualTo("CHECKOUT_ACTION_UNSUPPORTED");
        HttpResponse<String> invalid = buyer.post(
                "/api/buyer/v1/checkout/sessions/" + sid + "/actions",
                "{\"expectVersion\":" + (version + 1) + ",\"actions\":[{\"type\":\"SET_SHIPPING\",\"groupKey\":\""
                        + group
                        + "\",\"method\":\"STANDARD\"},{\"type\":\"SET_SHIPPING\",\"groupKey\":\"nope\",\"method\":\"STANDARD\"}]}");
        assertThat(body(invalid).get("code").asString()).isEqualTo("CHECKOUT_ACTION_INVALID");
        assertThat(body(invalid).get("details").get("index").asInt()).isEqualTo(1);
        // 错误体 message 与 details.reason 都按 key 解析，英文不变；内部字段不下发（#294）
        assertThat(body(invalid).get("message").asString()).isEqualTo("This shipment is no longer in your order.");
        assertThat(body(invalid).get("details").get("reason").asString())
                .isEqualTo("This shipment is no longer in your order.");
        assertThat(body(invalid).get("details").has("reasonKey")).isFalse();

        // 优惠码（迭代 2 SPI 桩：无效码提示）
        JsonNode promo = body(buyer.post(
                "/api/buyer/v1/checkout/sessions/" + sid + "/actions",
                "{\"expectVersion\":" + (version + 1)
                        + ",\"actions\":[{\"type\":\"APPLY_PROMO_CODE\",\"code\":\"save5\"}]}"));
        assertThat(component(promo, "promoCode")
                        .get("data")
                        .get("codes")
                        .get(0)
                        .get("valid")
                        .asBoolean())
                .isFalse();
        assertThat(component(promo, "promoCode")
                        .get("data")
                        .get("codes")
                        .get(0)
                        .get("code")
                        .asString())
                .isEqualTo("SAVE5");

        // 刷新页面恢复全部选择
        JsonNode refreshed = body(buyer.get("/api/buyer/v1/checkout/sessions/" + sid));
        assertThat(refreshed.get("version").asLong()).isEqualTo(version + 2);
        assertThat(component(refreshed, "shipping:" + group)
                        .get("data")
                        .get("method")
                        .asString())
                .isEqualTo("EXPEDITED");
        sessionSid = sid;
    }

    String sessionSid;
    String paidParent;
    Browser admin;

    @Test
    @Order(4)
    void submitPaysLocksStockAndIsIdempotent() throws Exception {
        JsonNode page = body(buyer.get("/api/buyer/v1/checkout/sessions/" + sessionSid));
        String token = submitToken(page);
        String pay = component(page, "summary")
                .get("data")
                .get("payAmount")
                .get("amount")
                .asString();
        String body = submitBody(page.get("version").asLong(), token, pay, "tok_success");
        HttpResponse<String> submitted = buyer.post("/api/buyer/v1/checkout/sessions/" + sessionSid + "/submit", body);
        assertThat(submitted.statusCode()).as(submitted.body()).isEqualTo(200);
        JsonNode r = body(submitted);
        assertThat(r.get("paymentStatus").asString()).isEqualTo("SUCCEEDED");
        paidParent = r.get("parentOrderNo").asString();
        assertThat(r.get("orderNos")).hasSize(1);
        assertThat(r.get("payAmount").get("amount").asString()).isEqualTo(pay);
        // 短单号（iteration-5 #1058）：字母 + 业务日 yyMMdd + 6 位随机数字，两个号都已占用
        String paidOrder = r.get("orderNos").get(0).asString();
        assertThat(paidParent).matches("P\\d{12}");
        assertThat(paidOrder).matches("S\\d{12}");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM order_no_claim WHERE order_no IN (?, ?)")
                        .params(paidParent, paidOrder)
                        .query(Long.class)
                        .single())
                .isEqualTo(2);

        // 落单：库存预占、限购计数（全站规则只限单笔，不计数）、父单待付款（PaySucceeded 尚未到达）
        assertThat(jdbc.sql("SELECT locked FROM stock WHERE offer_id = ?")
                        .param(OFFER_A)
                        .query(BigDecimal.class)
                        .single())
                .isEqualByComparingTo("1");
        assertThat(jdbc.sql("SELECT pay_status FROM parent_order WHERE parent_order_no = ?")
                        .param(paidParent)
                        .query(String.class)
                        .single())
                .isEqualTo("UNPAID");
        // 下单记录当时有效的条款版本（服务端按 site.legal.terms-version 记录，review 跟进 D #204）
        assertThat(jdbc.sql("SELECT terms_version FROM parent_order WHERE parent_order_no = ?")
                        .param(paidParent)
                        .query(String.class)
                        .single())
                .isEqualTo("2026-12-20");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM order_amount_detail WHERE parent_order_no = ?")
                        .param(paidParent)
                        .query(Long.class)
                        .single())
                .isGreaterThanOrEqualTo(5L);
        assertThat(jdbc.sql("SELECT ext_attrs FROM parent_order WHERE parent_order_no = ?")
                        .param(paidParent)
                        .query(String.class)
                        .single())
                .contains("For you");
        OrderCreated created = events.of(OrderCreated.class).stream()
                .filter(e -> e.bizNo().equals(paidParent))
                .findFirst()
                .orElseThrow();
        assertThat(created.cartItemIds()).hasSize(2);
        // 下单成功删除本次结算的购物车行
        await().atMost(Duration.ofSeconds(10))
                .until(() -> jdbc.sql("SELECT COUNT(*) FROM cart_item WHERE user_id = ?")
                                .param(Long.parseLong(buyerId))
                                .query(Long.class)
                                .single()
                        == 0L);

        // 同一 submitToken 重复提交：返回第一次的结果（会话已删除也一样）
        JsonNode again = body(buyer.post("/api/buyer/v1/checkout/sessions/" + sessionSid + "/submit", body));
        assertThat(again.get("parentOrderNo").asString()).isEqualTo(paidParent);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM parent_order WHERE submit_token = ?")
                        .param(token)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        JsonNode result = body(buyer.get("/api/buyer/v1/checkout/submit-results/" + token));
        assertThat(result.get("status").asString()).isEqualTo("CREATED");
        // 会话已删除
        HttpResponse<String> expired = buyer.get("/api/buyer/v1/checkout/sessions/" + sessionSid);
        assertThat(body(expired).get("code").asString()).isEqualTo("CHECKOUT_SESSION_EXPIRED");
        assertThat(body(expired).get("details").get("source").asString()).isEqualTo("FROM_CART");
        // 已下单：带上父单号，前端转到支付结果页（cn-#140）
        assertThat(body(expired).get("details").get("parentOrderNo").asString()).isEqualTo(paidParent);
    }

    @Test
    @Order(5)
    void paySucceededAdvancesOrderDeductsStockAndSendsOneConfirmation() throws Exception {
        publishPaid(paidParent, total(paidParent));
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(jdbc.sql("SELECT status FROM trade_order WHERE parent_order_no = ?")
                            .param(paidParent)
                            .query(String.class)
                            .list())
                    .containsOnly("WAIT_SHIP");
            assertThat(jdbc.sql("SELECT committed FROM stock WHERE offer_id = ?")
                            .param(OFFER_A)
                            .query(BigDecimal.class)
                            .single())
                    .isEqualByComparingTo("1");
            assertThat(jdbc.sql("SELECT locked FROM stock WHERE offer_id = ?")
                            .param(OFFER_A)
                            .query(BigDecimal.class)
                            .single())
                    .isEqualByComparingTo("0");
        });
        OrderPaid paid = events.of(OrderPaid.class).stream()
                .filter(e -> e.parentOrderNo().equals(paidParent))
                .findFirst()
                .orElseThrow();
        assertThat(paid.orderCountInParent()).isEqualTo(1);
        assertThat(paid.isFirstPaidOrderOfAccount()).isTrue();
        assertThat(paid.details())
                .extracting(OrderPaid.AmountDetailBrief::component)
                .contains("ITEM_PRICE", "FREIGHT", "TAX");
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            OutboundMessage m = mail.last("trade.buyer@example.test", "Order confirmed: " + paidParent);
            assertThat(m.textBody())
                    .contains("Air Purifier")
                    .contains("Visa ending in 4242")
                    .contains("Order total: $");
        });
        await().atMost(Duration.ofSeconds(10))
                .until(() -> tax.committed.stream().anyMatch(c -> c.endsWith("@" + paid.bizNo())));
        // 订单详情：已支付、支付方式摘要；列表只含自己的订单
        JsonNode detail = body(buyer.get("/api/buyer/v1/orders/" + paid.bizNo()));
        assertThat(detail.get("status").asString()).isEqualTo("WAIT_SHIP");
        assertThat(detail.get("statusText").asString()).isEqualTo("Ordered");
        assertThat(detail.get("paymentMethodBrief").asString()).isEqualTo("Visa •••• 4242");
        // 商品行展示税前金额（单价 × 数量）：各行相加等于价格明细的 Items，邮件商品行同一金额（变更 iteration-5 #698）
        BigDecimal linesItemAmount = BigDecimal.ZERO;
        for (JsonNode l : detail.get("lines")) {
            linesItemAmount = linesItemAmount.add(
                    new BigDecimal(l.get("itemAmount").get("amount").asString()));
        }
        assertThat(linesItemAmount)
                .isEqualByComparingTo(
                        detail.get("price").get("itemAmount").get("amount").asString());
        String firstLineItemAmount =
                detail.get("lines").get(0).get("itemAmount").get("amount").asString();
        assertThat(firstLineItemAmount)
                .isNotEqualTo(detail.get("lines")
                        .get(0)
                        .get("payAmount")
                        .get("amount")
                        .asString());
        assertThat(mail.last("trade.buyer@example.test", "Order confirmed: " + paidParent)
                        .textBody())
                .contains("  $" + firstLineItemAmount + "\n");
        JsonNode list = body(buyer.get("/api/buyer/v1/orders?tab=WAIT_SHIP"));
        assertThat(list.get("total").asLong()).isEqualTo(1);
        // 各页签数量与列表页签同一口径（小程序个人中心角标，cn-#56）
        JsonNode counts = body(buyer.get("/api/buyer/v1/orders/counts"));
        assertThat(counts.get("waitShip").asLong()).isEqualTo(1);
        for (String[] tab : new String[][] {
            {"WAIT_PAY", "waitPay"}, {"SHIPPED", "shipped"}, {"COMPLETED", "completed"}, {"AFTERSALE", "aftersale"}
        }) {
            assertThat(counts.get(tab[1]).asLong())
                    .as(tab[0])
                    .isEqualTo(body(buyer.get("/api/buyer/v1/orders?tab=" + tab[0] + "&size=1"))
                            .get("total")
                            .asLong());
        }
        assertThat(new Browser().get("/api/buyer/v1/orders/counts").statusCode())
                .isEqualTo(401);
        JsonNode result = body(buyer.get("/api/buyer/v1/orders/parents/" + paidParent + "/payment-result"));
        assertThat(result.get("status").asString()).isEqualTo("SUCCEEDED");
        assertThat(result.get("orders")).hasSize(1);
        Browser other = new Browser();
        login(other, "someone.else@example.test");
        assertThat(other.get("/api/buyer/v1/orders/" + paid.bizNo()).statusCode())
                .isEqualTo(404);
        // 重复投递 PaySucceeded：幂等
        publishPaid(paidParent, total(paidParent));
        Thread.sleep(500);
        assertThat(events.of(OrderPaid.class).stream()
                        .filter(e -> e.parentOrderNo().equals(paidParent))
                        .count())
                .isEqualTo(1);
    }

    @Test
    @Order(6)
    void multiWarehouseSplitsIntoTwoOrdersAndOneEmail() throws Exception {
        stock.multiWarehouse = true;
        stock.secondWarehouseOffers.add(OFFER_B);
        try {
            JsonNode page = buyNow(caAddressId, OFFER_A, OFFER_B);
            JsonNode groups = component(page, "submitBar").get("data");
            assertThat(groups.get("orderCount").asInt()).isEqualTo(2);
            String sid = page.get("sid").asString();
            JsonNode r = body(buyer.post(
                    "/api/buyer/v1/checkout/sessions/" + sid + "/submit",
                    submitBody(page.get("version").asLong(), submitToken(page), payOf(page), "tok_success")));
            assertThat(r.get("orderNos")).hasSize(2);
            String parent = r.get("parentOrderNo").asString();
            assertThat(jdbc.sql("SELECT warehouse_id FROM trade_order WHERE parent_order_no = ? ORDER BY warehouse_id")
                            .param(parent)
                            .query(Long.class)
                            .list())
                    .containsExactly(1L, 2L);
            // 运费按卖家 + 配送方 + 配送方式一次计算（多仓不重复收费），按重量分摊到两个子单
            BigDecimal freight = jdbc.sql("SELECT total_freight FROM parent_order WHERE parent_order_no = ?")
                    .param(parent)
                    .query(BigDecimal.class)
                    .single();
            assertThat(freight).isEqualByComparingTo("5.99");
            publishPaid(parent, total(parent));
            await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
                assertThat(stock.deducted).hasSize(2);
                assertThat(events.of(OrderPaid.class).stream()
                                .filter(e -> e.parentOrderNo().equals(parent))
                                .count())
                        .isEqualTo(2);
                assertThat(mail.sent.stream()
                                .filter(m -> m.subject().equals("Order confirmed: " + parent))
                                .count())
                        .isEqualTo(1);
            });
            OutboundMessage m = mail.last("trade.buyer@example.test", "Order confirmed: " + parent);
            assertThat(m.textBody())
                    .contains("2 shipments")
                    .contains("HEPA Filter")
                    .contains("Air Purifier");
        } finally {
            stock.multiWarehouse = false;
        }
    }

    @Test
    @Order(7)
    void priceChangeIsReportedWithLatestPage() throws Exception {
        JsonNode page = buyNow(caAddressId, OFFER_B);
        String sid = page.get("sid").asString();
        String oldToken = submitToken(page);
        catalog.setPrice(OFFER_B, "21.99");
        HttpResponse<String> changed = buyer.post(
                "/api/buyer/v1/checkout/sessions/" + sid + "/submit",
                submitBody(page.get("version").asLong(), oldToken, payOf(page), "tok_success"));
        assertThat(changed.statusCode()).as(changed.body()).isEqualTo(409);
        JsonNode err = body(changed);
        assertThat(err.get("code").asString()).isEqualTo("TRADE_PRICE_CHANGED");
        JsonNode latest = err.get("details").get("latest");
        assertThat(latest.get("pageCode").asString()).isEqualTo("CHECKOUT");
        assertThat(latest.get("messages").toString()).contains("PRICE_CHANGED");
        String newToken = submitToken(latest);
        assertThat(newToken).isNotEqualTo(oldToken);
        assertThat(body(buyer.get("/api/buyer/v1/checkout/submit-results/" + oldToken))
                        .get("status")
                        .asString())
                .isEqualTo("ABORTED");
        await().atMost(Duration.ofSeconds(5))
                .until(() -> events.of(SubmitAborted.class).stream().anyMatch(e -> "PRICE_CHANGED".equals(e.reason())));
        // 确认新金额后提交成功（支付失败：订单停在待付款，可重新支付）
        JsonNode ok = body(buyer.post(
                "/api/buyer/v1/checkout/sessions/" + sid + "/submit",
                submitBody(latest.get("version").asLong(), newToken, payOf(latest), "tok_decline")));
        assertThat(ok.get("paymentStatus").asString()).isEqualTo("FAILED");
        assertThat(ok.get("failReason").asString()).isEqualTo("CARD_DECLINED");
        String parent = ok.get("parentOrderNo").asString();
        JsonNode result = body(buyer.get("/api/buyer/v1/orders/parents/" + parent + "/payment-result"));
        assertThat(result.get("status").asString()).isEqualTo("FAILED");
        // 重新支付（需要 3DS）
        JsonNode repay = body(buyer.send(
                "POST",
                "/api/buyer/v1/orders/parents/" + parent + "/pay",
                "{\"paymentMethod\":{\"methodType\":\"CARD\",\"confirmationRef\":\"tok_3ds\"}}",
                true));
        assertThat(repay.get("paymentStatus").asString()).isEqualTo("REQUIRES_ACTION");
        assertThat(repay.get("nextActionClientSecret").asString()).isEqualTo("pi_3ds_secret");
        catalog.setPrice(OFFER_B, "19.99");
    }

    @Test
    @Order(8)
    void unpaidOrderTimesOutAndReleasesStock() throws Exception {
        BigDecimal lockedBefore = jdbc.sql("SELECT locked FROM stock WHERE offer_id = ?")
                .param(OFFER_B)
                .query(BigDecimal.class)
                .single();
        JsonNode page = buyNow(caAddressId, OFFER_B);
        JsonNode r = body(buyer.post(
                "/api/buyer/v1/checkout/sessions/" + page.get("sid").asString() + "/submit",
                submitBody(page.get("version").asLong(), submitToken(page), payOf(page), "tok_decline")));
        String parent = r.get("parentOrderNo").asString();
        assertThat(jdbc.sql("SELECT locked FROM stock WHERE offer_id = ?")
                        .param(OFFER_B)
                        .query(BigDecimal.class)
                        .single())
                .isEqualByComparingTo(lockedBefore.add(BigDecimal.ONE));
        // 未到期：读时判定不关单
        assertThat(closer.close(parent, CloseReason.PAY_TIMEOUT, OperatorType.SYSTEM, null))
                .isEqualTo(OrderCloseService.Result.NOT_DUE);
        jdbc.sql("UPDATE parent_order SET pay_deadline = ? WHERE parent_order_no = ?")
                .params(java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).minusMinutes(20), parent)
                .update();
        // 支付处理中：顺延 5 分钟
        payment.closeOutcome = CloseOutcome.PAYING;
        assertThat(closer.close(parent, CloseReason.PAY_TIMEOUT, OperatorType.SYSTEM, null))
                .isEqualTo(OrderCloseService.Result.POSTPONED);
        assertThat(jdbc.sql("SELECT close_retry_count FROM parent_order WHERE parent_order_no = ?")
                        .param(parent)
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);
        payment.closeOutcome = CloseOutcome.CLOSABLE;
        assertThat(closer.close(parent, CloseReason.PAY_TIMEOUT, OperatorType.SYSTEM, null))
                .isEqualTo(OrderCloseService.Result.CLOSED);
        assertThat(jdbc.sql("SELECT status FROM trade_order WHERE parent_order_no = ?")
                        .param(parent)
                        .query(String.class)
                        .single())
                .isEqualTo("CLOSED");
        assertThat(jdbc.sql("SELECT locked FROM stock WHERE offer_id = ?")
                        .param(OFFER_B)
                        .query(BigDecimal.class)
                        .single())
                .isEqualByComparingTo(lockedBefore);
        assertThat(events.of(OrderClosed.class).stream()
                        .anyMatch(e -> e.parentOrderNo().equals(parent) && "PAY_TIMEOUT".equals(e.reason())))
                .isTrue();
        assertThat(closer.close(parent, CloseReason.PAY_TIMEOUT, OperatorType.SYSTEM, null))
                .isEqualTo(OrderCloseService.Result.ALREADY_DONE);

        // 到账金额不符（变更 iteration-5 #821）：不推进、不按“关单后到账”退款，客服开一张 P1 系统工单转人工
        publishPaid(parent, total(parent).add(BigDecimal.ONE));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(
                                jdbc.sql("SELECT priority FROM cs_case WHERE source_type = 'PAY_AMOUNT_MISMATCH'"
                                                + " AND source_no = ?")
                                        .param("PAY" + parent)
                                        .query(String.class)
                                        .list())
                        .containsExactly("P1"));
        assertThat(events.of(PaidAfterClosed.class).stream()
                        .noneMatch(e -> e.bizNo().equals(parent)))
                .isTrue();

        // 关单后到账：不推进、不扣库存，发 PaidAfterClosed；退款成功后记退款账本
        publishPaid(parent, total(parent));
        await().atMost(Duration.ofSeconds(20))
                .until(() -> events.of(PaidAfterClosed.class).stream()
                        .anyMatch(e -> e.bizNo().equals(parent)));
        assertThat(jdbc.sql("SELECT status FROM trade_order WHERE parent_order_no = ?")
                        .param(parent)
                        .query(String.class)
                        .single())
                .isEqualTo("CLOSED");
        tx.executeWithoutResult(s -> publisher.publishEvent(new RefundSucceeded(
                UUID.randomUUID().toString(),
                "TXN-" + parent,
                Instant.now(),
                "R" + parent,
                "PAID_AFTER_CLOSED",
                "PAY" + parent,
                parent,
                "TXN-" + parent,
                Money.usd(total(parent)),
                "ONLINE",
                Instant.now(),
                "self.vsmall.2c")));
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(jdbc.sql("SELECT refund_status FROM trade_order WHERE parent_order_no = ?")
                            .param(parent)
                            .query(String.class)
                            .single())
                    .isEqualTo("FULL");
            assertThat(jdbc.sql("SELECT COALESCE(SUM(amount), 0) FROM order_refund_detail WHERE biz_no = ?")
                            .param("TXN-" + parent)
                            .query(BigDecimal.class)
                            .single())
                    .isEqualByComparingTo(total(parent));
        });
        await().atMost(Duration.ofSeconds(20))
                .until(() -> mail.sent.stream()
                        .anyMatch(m -> m.subject().contains("About your payment for order " + parent)));
        // 同一笔退款以新的事件 id 再投递（如支付补发）：退款账本按 (bizNo, 子单) 幂等跳过——监听正常完成（修复前撞唯一键失败、
        // 事件发布登记永远未完成），不重复记账、已退不超实付
        String redelivered = UUID.randomUUID().toString();
        tx.executeWithoutResult(s -> publisher.publishEvent(new RefundSucceeded(
                redelivered,
                "TXN-" + parent,
                Instant.now(),
                "R" + parent,
                "PAID_AFTER_CLOSED",
                "PAY" + parent,
                parent,
                "TXN-" + parent,
                Money.usd(total(parent)),
                "ONLINE",
                Instant.now(),
                "self.vsmall.2c")));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(jdbc.sql(
                                        "SELECT COUNT(*) FROM EVENT_PUBLICATION WHERE completion_date IS NULL"
                                                + " AND listener_id LIKE '%OrderPaymentListener%' AND serialized_event LIKE ?")
                                .param("%" + redelivered + "%")
                                .query(Long.class)
                                .single())
                        .isZero());
        assertThat(jdbc.sql("SELECT COUNT(*) FROM EVENT_PUBLICATION WHERE listener_id LIKE '%OrderPaymentListener%'"
                                + " AND serialized_event LIKE ?")
                        .param("%" + redelivered + "%")
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        assertThat(jdbc.sql("SELECT COALESCE(SUM(amount), 0) FROM order_refund_detail WHERE biz_no = ?")
                        .param("TXN-" + parent)
                        .query(BigDecimal.class)
                        .single())
                .isEqualByComparingTo(total(parent));
        assertThat(jdbc.sql("SELECT COALESCE(SUM(refunded_amount), 0) FROM trade_order WHERE parent_order_no = ?")
                        .param(parent)
                        .query(BigDecimal.class)
                        .single())
                .isEqualByComparingTo(total(parent));
    }

    @Test
    @Order(9)
    void buyerCancelReleasesAndPayingBlocksCancel() throws Exception {
        JsonNode page = buyNow(caAddressId, OFFER_B);
        JsonNode r = body(buyer.post(
                "/api/buyer/v1/checkout/sessions/" + page.get("sid").asString() + "/submit",
                submitBody(page.get("version").asLong(), submitToken(page), payOf(page), "tok_decline")));
        String orderNo = r.get("orderNos").get(0).asString();
        JsonNode detail = body(buyer.get("/api/buyer/v1/orders/" + orderNo));
        assertThat(detail.get("actions").toString()).contains("CANCEL").contains("PAY");
        payment.closeOutcome = CloseOutcome.PAYING;
        HttpResponse<String> paying = buyer.post("/api/buyer/v1/orders/" + orderNo + "/cancel", "{}");
        assertThat(body(paying).get("code").asString()).isEqualTo("TRADE_PAYMENT_IN_PROGRESS");
        payment.closeOutcome = CloseOutcome.CLOSABLE;
        assertThat(buyer.post("/api/buyer/v1/orders/" + orderNo + "/cancel", "{}")
                        .statusCode())
                .isEqualTo(204);
        assertThat(jdbc.sql("SELECT close_reason FROM trade_order WHERE order_no = ?")
                        .param(orderNo)
                        .query(String.class)
                        .single())
                .isEqualTo("BUYER_CANCEL");
        // 幂等
        assertThat(buyer.post("/api/buyer/v1/orders/" + orderNo + "/cancel", "{}")
                        .statusCode())
                .isEqualTo(204);
    }

    @Test
    @Order(10)
    void purchaseLimitBlocksSubmitAndAdminSeesOrders() throws Exception {
        admin = new Browser();
        adminLogin(admin);
        HttpResponse<String> saved = admin.post(
                "/api/admin/v1/purchase-limits",
                "{\"scope\":\"OFFER\",\"scopeId\":\"" + OFFER_LIMITED
                        + "\",\"perBuyerMax\":\"2\",\"window\":\"DAY\",\"dimensions\":[\"ACCOUNT\"]}");
        assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
        assertThat(body(admin.get("/api/admin/v1/purchase-limits?scope=OFFER&scopeId=" + OFFER_LIMITED)))
                .hasSize(1);
        JsonNode limits = body(buyer.get("/api/buyer/v1/purchase-limits?offerIds=" + OFFER_LIMITED));
        assertThat(limits.get(0).get("perBuyerMax").asString()).isEqualTo("2");

        JsonNode page = body(buyer.post(
                "/api/buyer/v1/checkout/sessions",
                "{\"source\":\"BUY_NOW\",\"buyNowLines\":[{\"offerId\":\"" + OFFER_LIMITED
                        + "\",\"quantity\":\"3\"}],\"addressId\":\"" + caAddressId + "\"}"));
        assertThat(page.get("messages").toString()).contains("LIMIT_EXCEEDED");
        assertThat(component(page, "submitBar").get("data").get("submittable").asBoolean())
                .isFalse();
        HttpResponse<String> blocked = buyer.post(
                "/api/buyer/v1/checkout/sessions/" + page.get("sid").asString() + "/submit",
                submitBody(page.get("version").asLong(), submitToken(page), payOf(page), "tok_success"));
        assertThat(body(blocked).get("code").asString()).isEqualTo("TRADE_SUBMIT_BLOCKED");
        // details.reason 按 reasonKey 本地化后仍是同样的英文，内部字段 reasonKey / reasonArgs 不下发（#291）
        JsonNode blockedDetails = body(blocked).get("details");
        assertThat(blockedDetails.get("code").asString()).isEqualTo("LIMIT_EXCEEDED");
        assertThat(blockedDetails.get("reason").asString()).isEqualTo("Limit 2 per customer. You can buy 2 more.");
        assertThat(blockedDetails.has("reasonKey")).isFalse();
        assertThat(blockedDetails.has("reasonArgs")).isFalse();
        // 改为 2 件后可提交，计数写入 purchase_record
        JsonNode fixed = body(buyer.post(
                "/api/buyer/v1/checkout/sessions/" + page.get("sid").asString() + "/actions",
                "{\"expectVersion\":"
                        + page.get("version").asLong() + ",\"actions\":[{\"type\":\"CHANGE_QTY\",\"lineKey\":\""
                        + lines(page).get(0).get("data").get("lineKey").asString()
                        + "\",\"quantity\":\"2\"}]}"));
        JsonNode ok = body(buyer.post(
                "/api/buyer/v1/checkout/sessions/" + page.get("sid").asString() + "/submit",
                submitBody(fixed.get("version").asLong(), submitToken(fixed), payOf(fixed), "tok_success")));
        assertThat(ok.get("paymentStatus").asString()).isEqualTo("SUCCEEDED");
        assertThat(jdbc.sql(
                                "SELECT COALESCE(SUM(quantity), 0) FROM purchase_record WHERE offer_id = ? AND status = 'COUNTED'")
                        .param(OFFER_LIMITED)
                        .query(BigDecimal.class)
                        .single())
                .isEqualByComparingTo("2");

        // 管理后台订单查询：脱敏、日志
        JsonNode search = body(admin.get("/api/admin/v1/orders?parentOrderNo=" + paidParent));
        assertThat(search.get("total").asLong()).isEqualTo(1);
        String orderNo = search.get("items").get(0).get("orderNo").asString();
        assertThat(search.get("items").get(0).get("buyerMasked").asString()).doesNotContain("trade.buyer@example.test");
        assertThat(search.get("items").get(0).get("buyerId").asString())
                .isEqualTo(String.valueOf(jdbc.sql("SELECT user_id FROM trade_order WHERE order_no = ?")
                        .param(orderNo)
                        .query(Long.class)
                        .single()));
        JsonNode adminDetail = body(admin.get("/api/admin/v1/orders/" + orderNo));
        assertThat(adminDetail.get("status").asString()).isEqualTo("WAIT_SHIP");
        assertThat(adminDetail.get("receiver").get("zip").asString()).isEqualTo("73301");
        // 查看未脱敏收货人留痕（cn-#65）
        assertThat(jdbc.sql(
                                "SELECT COUNT(*) FROM operation_log WHERE action = 'trade:order:pii:view' AND target_id = ?")
                        .param(orderNo)
                        .query(Long.class)
                        .single())
                .isGreaterThanOrEqualTo(1L);
        JsonNode logs = body(admin.get("/api/admin/v1/orders/" + orderNo + "/logs"));
        assertThat(logs.toString()).contains("CREATE").contains("PAY");

        // 后台验收 D3：按买家邮箱（请求体、大小写不敏感）、商品（offerId / 标题）查询，列表带商品摘要与解析出的买家 id
        JsonNode byEmail = body(admin.post(
                "/api/admin/v1/orders/search",
                "{\"buyerEmail\":\"Trade.Buyer@Example.test\",\"parentOrderNo\":\"" + paidParent + "\"}"));
        assertThat(byEmail.get("total").asLong()).isEqualTo(1);
        assertThat(byEmail.get("buyerUserId").asString()).isNotBlank();
        assertThat(byEmail.get("items").get(0).get("itemSummary").asString()).isNotBlank();
        // 订单号一个入口（变更 iteration-5 #1075）：完整子单号、父单号、小写、后四位、S / P 加开头几位都能查到
        for (String no : List.of(
                orderNo,
                paidParent,
                " " + orderNo.toLowerCase(java.util.Locale.ROOT) + " ",
                orderNo.substring(orderNo.length() - 4),
                paidParent.substring(paidParent.length() - 4),
                orderNo.substring(0, 11),
                paidParent.substring(0, 11))) {
            JsonNode byNo =
                    body(admin.post("/api/admin/v1/orders/search", "{\"orderNo\":\"" + no + "\",\"size\":100}"));
            assertThat(byNo.get("items").toString()).as(no).contains("\"" + orderNo + "\"");
        }
        assertThat(body(admin.post("/api/admin/v1/orders/search", "{\"orderNo\":\"S" + paidParent.substring(1) + "\"}"))
                        .get("items")
                        .toString())
                .as("S 开头不查父单号")
                .doesNotContain(paidParent);
        assertThat(body(admin.post("/api/admin/v1/orders/search", "{\"buyerEmail\":\"nobody@example.test\"}"))
                        .get("total")
                        .asLong())
                .isZero();
        long paidOffer = jdbc.sql("SELECT offer_id FROM order_item WHERE order_no = ? AND item_type = 'GOODS' LIMIT 1")
                .param(orderNo)
                .query(Long.class)
                .single();
        assertThat(body(admin.get("/api/admin/v1/orders?parentOrderNo=" + paidParent + "&product=" + paidOffer))
                        .get("total")
                        .asLong())
                .isEqualTo(1);
        assertThat(body(admin.get("/api/admin/v1/orders?parentOrderNo=" + paidParent + "&product=no-such-title-zz"))
                        .get("total")
                        .asLong())
                .isZero();
    }

    @Test
    @Order(11)
    void giftLinePriceCalcSellerViewAndSubmitResults() throws Exception {
        promotion.giftOfferId = OFFER_GIFT;
        try {
            JsonNode page = buyNow(caAddressId, OFFER_B);
            assertThat(lines(page))
                    .extracting(l -> l.get("data").get("itemType").asString())
                    .contains("GIFT");
            JsonNode r = body(buyer.post(
                    "/api/buyer/v1/checkout/sessions/" + page.get("sid").asString() + "/submit",
                    submitBody(page.get("version").asLong(), submitToken(page), payOf(page), "tok_success")));
            String orderNo = r.get("orderNos").get(0).asString();
            assertThat(jdbc.sql("SELECT pay_amount FROM order_item WHERE order_no = ? AND item_type = 'GIFT'")
                            .param(orderNo)
                            .query(BigDecimal.class)
                            .single())
                    .isEqualByComparingTo("0");
            assertThat(jdbc.sql("SELECT COUNT(*) FROM order_amount_detail WHERE order_no = ? AND type = 'GIFT_PROMO'")
                            .param(orderNo)
                            .query(Long.class)
                            .single())
                    .isEqualTo(1L);
        } finally {
            promotion.giftOfferId = null;
        }

        // 详情页预估到手价与购物车小计（营销空实现：到手价 = 有效价）
        var display = priceCalc.display(
                new com.yuanyuan.trade.api.PriceCalcApi.DisplayPriceQuery(List.of(OFFER_A, 999_999L), null, null));
        assertThat(display).hasSize(1);
        assertThat(display.getFirst().estimatedFinalPrice()).isEqualTo(Money.usd("129.00"));
        var cart = priceCalc.cart(
                null,
                List.of(
                        new com.yuanyuan.trade.api.PriceCalcApi.CartLineInput(
                                "x", OFFER_A, null, List.of(), com.yuanyuan.common.Quantity.of(2), true),
                        new com.yuanyuan.trade.api.PriceCalcApi.CartLineInput(
                                "y", OFFER_B, null, List.of(), com.yuanyuan.common.Quantity.ONE, false)));
        assertThat(cart.itemAmount()).isEqualTo(Money.usd("258.00"));
        assertThat(priceCalc.cart(null, List.of()).itemAmount()).isEqualTo(Money.zero());

        // 卖家视角（管理后台自营 seller_id = 1）
        var rows = sellerOrders.list(new com.yuanyuan.trade.api.SellerOrderApi.SellerOrderQuery(
                1L,
                java.util.Set.of(com.yuanyuan.trade.api.OrderStatus.WAIT_SHIP),
                FulfillmentType.PHYSICAL,
                null,
                null,
                null,
                paidParent,
                new com.yuanyuan.common.PageQuery(1, 20)));
        assertThat(rows.total()).isEqualTo(1);
        assertThat(sellerOrders.detail(1L, rows.items().getFirst().orderNo()).status())
                .isEqualTo(com.yuanyuan.trade.api.OrderStatus.WAIT_SHIP);

        // 提交结果：未提交、处理中
        assertThat(body(buyer.get("/api/buyer/v1/checkout/submit-results/never-submitted"))
                        .get("abortReason")
                        .asString())
                .isEqualTo("NOT_SUBMITTED");
        redis.opsForValue().set("trade:submit_token:busy-token:processing", "1", Duration.ofMinutes(1));
        assertThat(body(buyer.get("/api/buyer/v1/checkout/submit-results/busy-token"))
                        .get("status")
                        .asString())
                .isEqualTo("PROCESSING");

        // 付款前按支付方式身份复核不通过：风控票据 BLOCK，支付失败、订单停在待付款
        promotion.identityAllowed = false;
        try {
            JsonNode page = buyNow(caAddressId, OFFER_B);
            JsonNode blocked = body(buyer.post(
                    "/api/buyer/v1/checkout/sessions/" + page.get("sid").asString() + "/submit",
                    submitBody(page.get("version").asLong(), submitToken(page), payOf(page), "tok_success")));
            assertThat(blocked.get("paymentStatus").asString()).isEqualTo("FAILED");
            assertThat(blocked.get("failReason").asString()).isEqualTo("RISK_BLOCKED");
        } finally {
            promotion.identityAllowed = true;
        }
    }

    @Test
    @Order(12)
    void allocationInAnotherWarehouseIsReportedAsChange() throws Exception {
        stock.multiWarehouse = true;
        stock.lockInSecondWarehouse = true;
        try {
            JsonNode page = buyNow(caAddressId, OFFER_A);
            HttpResponse<String> r = buyer.post(
                    "/api/buyer/v1/checkout/sessions/" + page.get("sid").asString() + "/submit",
                    submitBody(page.get("version").asLong(), submitToken(page), payOf(page), "tok_success"));
            assertThat(r.statusCode()).as(r.body()).isEqualTo(409);
            assertThat(body(r).get("details").get("reasons").toString()).contains("GROUP_CHANGED");
            assertThat(body(r).get("details").get("latest").get("messages").toString())
                    .contains("GROUP_CHANGED");
        } finally {
            stock.multiWarehouse = false;
            stock.lockInSecondWarehouse = false;
        }
    }

    // ---------------------------------------------------------------- 切片 5：税务补算与计数校正

    @Autowired
    com.yuanyuan.trade.application.tax.TaxRecalcService taxRecalc;

    @Autowired
    com.yuanyuan.trade.application.limit.CounterReconciler reconciler;

    @Test
    @Order(13)
    void estimatedTaxIsRecalculatedWhenEngineIsBackAndDifferenceIsReported() throws Exception {
        tax.estimated = true;
        String parent;
        String orderNo;
        BigDecimal estimatedTax;
        try {
            JsonNode page = buyNow(caAddressId, OFFER_B);
            JsonNode r = body(buyer.post(
                    "/api/buyer/v1/checkout/sessions/" + page.get("sid").asString() + "/submit",
                    submitBody(page.get("version").asLong(), submitToken(page), payOf(page), "tok_success")));
            parent = r.get("parentOrderNo").asString();
            orderNo = r.get("orderNos").get(0).asString();
            estimatedTax = jdbc.sql("SELECT tax_amount FROM trade_order WHERE order_no = ?")
                    .param(orderNo)
                    .query(BigDecimal.class)
                    .single();
            publishPaid(parent, total(parent));
            // OrderPaid（tax_estimated）→ 登记补算，不提交税务
            await().atMost(Duration.ofSeconds(20))
                    .until(() -> jdbc.sql("SELECT COUNT(*) FROM order_tax_recalc WHERE order_no = ?")
                                    .param(orderNo)
                                    .query(Long.class)
                                    .single()
                            == 1L);
            assertThat(tax.committed).noneMatch(c -> c.endsWith("@" + orderNo));
            // 引擎仍不可用（估算）：留在 PENDING，记一次尝试
            taxRecalc.runOnce();
            assertThat(recalcRow(orderNo).get("status")).isEqualTo("PENDING");
            assertThat(((Number) recalcRow(orderNo).get("attempts")).intValue()).isEqualTo(1);
            assertThat(recalcRow(orderNo).get("last_error")).isEqualTo("ENGINE_UNAVAILABLE");
        } finally {
            tax.estimated = false;
        }
        // 引擎恢复（税率与估算不同）：按父单重算、记录差异、用新计算 ID 提交；订单金额不变
        BigDecimal payBefore = total(parent);
        tax.rate = new BigDecimal("0.0800");
        try {
            com.yuanyuan.trade.application.tax.TaxRecalcService.RunResult run = taxRecalc.runOnce();
            assertThat(run.committed()).isGreaterThanOrEqualTo(1);
        } finally {
            tax.rate = new BigDecimal("0.0725");
        }
        Map<String, Object> row = recalcRow(orderNo);
        assertThat(row.get("status")).isEqualTo("COMMITTED");
        // 19.99 × 8% = 1.60；运费税另计
        BigDecimal engineTax = (BigDecimal) row.get("engine_tax");
        assertThat(engineTax).isGreaterThan(estimatedTax);
        assertThat((BigDecimal) row.get("diff_amount")).isEqualByComparingTo(engineTax.subtract(estimatedTax));
        assertThat(tax.committed).contains(row.get("calculation_id") + "@" + orderNo);
        assertThat(total(parent)).isEqualByComparingTo(payBefore);
        // 再跑一轮：已提交的不再处理
        int commitsBefore = tax.committed.size();
        taxRecalc.runOnce();
        assertThat(tax.committed).hasSize(commitsBefore);

        // 管理后台差异报表（settlement:read）
        HttpResponse<String> list = admin.get("/api/admin/v1/settlement/tax-recalc?orderNo=" + parent);
        assertThat(list.statusCode()).as(list.body()).isEqualTo(200);
        JsonNode item = body(list).get("items").get(0);
        assertThat(item.get("orderNo").asString()).isEqualTo(orderNo);
        assertThat(item.get("status").asString()).isEqualTo("COMMITTED");
        assertThat(item.get("shipToState").asString()).isEqualTo("CA");
        assertThat(new BigDecimal(item.get("difference").get("amount").asString()))
                .isEqualByComparingTo(engineTax.subtract(estimatedTax));
        JsonNode summary = body(admin.get("/api/admin/v1/settlement/tax-recalc/summary?status=COMMITTED"));
        assertThat(summary.get("recalculated").asLong()).isGreaterThanOrEqualTo(1);
        assertThat(summary.get("pending").asLong()).isZero();
        assertThat(new BigDecimal(summary.get("differenceTotal").get("amount").asString()))
                .isGreaterThanOrEqualTo(engineTax.subtract(estimatedTax));
        assertThat(admin.get("/api/admin/v1/settlement/tax-recalc?status=NOPE").statusCode())
                .isEqualTo(400);
        assertThat(admin.get("/api/admin/v1/settlement/tax-recalc?paidFrom=bad").statusCode())
                .isEqualTo(400);
        // 买家与无权限员工不可访问
        assertThat(buyer.get("/api/admin/v1/settlement/tax-recalc").statusCode())
                .isIn(401, 403);
    }

    @Test
    @Order(14)
    void countersAreCorrectedFromOrdersAfterTwoConsistentObservations() throws Exception {
        String accountKey = "trade:unpaid:ACCOUNT:" + buyerId;
        long unpaid = jdbc.sql("SELECT COUNT(*) FROM parent_order WHERE pay_status = 'UNPAID' AND user_id = ?")
                .param(Long.parseLong(buyerId))
                .query(Long.class)
                .single();
        // 残留：进程中断留下的多计数、没有订单对应的设备键
        redis.opsForValue().set(accountKey, String.valueOf(unpaid + 4));
        redis.opsForValue().set("trade:unpaid:DEVICE:stray-device-hash", "2");
        var first = reconciler.reconcileUnpaid();
        assertThat(first.mismatched()).isGreaterThanOrEqualTo(2);
        assertThat(first.corrected()).isZero();
        assertThat(redis.opsForValue().get(accountKey)).isEqualTo(String.valueOf(unpaid + 4));
        // 两轮之间计数又变了（在途提交）：不修正，重新观察
        redis.opsForValue().increment(accountKey);
        var second = reconciler.reconcileUnpaid();
        assertThat(redis.opsForValue().get(accountKey)).isEqualTo(String.valueOf(unpaid + 5));
        assertThat(redis.hasKey("trade:unpaid:DEVICE:stray-device-hash")).isFalse();
        assertThat(second.corrected()).isGreaterThanOrEqualTo(1);
        // 连续两轮同一差异：按待付款父单数修正
        reconciler.reconcileUnpaid();
        assertThat(redis.opsForValue().get(accountKey)).isEqualTo(unpaid == 0 ? null : String.valueOf(unpaid));
        assertThat(reconciler.reconcileUnpaid().mismatched()).isZero();

        // 限购计数（Order 10 的 DAY 规则）：多计 3 件 → 两轮后回到 purchase_record 合计
        String limitKey = null;
        try (var c = redis.scan(org.springframework.data.redis.core.ScanOptions.scanOptions()
                .match("trade:limit:*:ACCOUNT:" + buyerId)
                .build())) {
            if (c.hasNext()) {
                limitKey = c.next();
            }
        }
        assertThat(limitKey).isNotNull();
        String[] p = limitKey.split(":");
        BigDecimal counted = jdbc.sql("SELECT COALESCE(SUM(quantity), 0) FROM purchase_record WHERE limit_id = ?"
                        + " AND window_key = ? AND user_id = ? AND status = 'COUNTED'")
                .params(Long.parseLong(p[2]), p[3], Long.parseLong(buyerId))
                .query(BigDecimal.class)
                .single();
        redis.opsForValue().set(limitKey, counted.add(new BigDecimal("3")).toPlainString(), Duration.ofDays(400));
        assertThat(reconciler.reconcileLimits().corrected()).isZero();
        assertThat(reconciler.reconcileLimits().corrected()).isEqualTo(1);
        assertThat(new BigDecimal(redis.opsForValue().get(limitKey))).isEqualByComparingTo(counted);
        // 修正保留原过期时间（KEEPTTL）
        assertThat(redis.getExpire(limitKey)).isGreaterThan(Duration.ofDays(399).toSeconds());
    }

    // ---------------------------------------------------------------- 迭代 3 切片 4：付款后推进、收入确认、取消、改地址、运营操作、巡检

    @Autowired
    com.yuanyuan.trade.api.TradeInternalApi tradeInternal;

    @Autowired
    com.yuanyuan.trade.application.order.OrderCompletionService completion;

    @Autowired
    com.yuanyuan.report.application.ConsistencyCheckService consistency;

    @Autowired
    com.yuanyuan.settlement.api.LedgerQueryApi ledger;

    /** 下一张已付款子单（buyNow → 提交 → PaySucceeded → WAIT_SHIP），返回子单号。 */
    String paidOrder(String address, long offer) throws Exception {
        JsonNode page = buyNow(address, offer);
        JsonNode r = body(buyer.post(
                "/api/buyer/v1/checkout/sessions/" + page.get("sid").asString() + "/submit",
                submitBody(page.get("version").asLong(), submitToken(page), payOf(page), "tok_success")));
        String parent = r.get("parentOrderNo").asString();
        publishPaid(parent, total(parent));
        String orderNo = r.get("orderNos").get(0).asString();
        await().atMost(Duration.ofSeconds(20)).until(() -> "WAIT_SHIP".equals(orderStatus(orderNo)));
        return orderNo;
    }

    String orderStatus(String orderNo) {
        return jdbc.sql("SELECT status FROM trade_order WHERE order_no = ?")
                .param(orderNo)
                .query(String.class)
                .single();
    }

    String parentOf(String orderNo) {
        return jdbc.sql("SELECT parent_order_no FROM trade_order WHERE order_no = ?")
                .param(orderNo)
                .query(String.class)
                .single();
    }

    void publish(Object event) {
        tx.executeWithoutResult(s -> publisher.publishEvent(event));
    }

    void ship(String orderNo) {
        String parent = parentOf(orderNo);
        Instant at = Instant.now();
        publish(new com.yuanyuan.events.fulfillment.PackageShipped(
                UUID.randomUUID().toString(),
                "PK" + orderNo,
                at,
                orderNo,
                parent,
                Long.parseLong(buyerId),
                1L,
                "DO" + orderNo,
                "PK" + orderNo,
                "USPS",
                "GROUND",
                "9400" + orderNo,
                null,
                null,
                null,
                at,
                List.of(),
                "self.vsmall.2c"));
        publish(new com.yuanyuan.events.fulfillment.OrderShipped(
                UUID.randomUUID().toString(),
                orderNo,
                at,
                orderNo,
                parent,
                Long.parseLong(buyerId),
                1L,
                List.of("DO" + orderNo),
                at,
                true,
                DeliveryBy.PLATFORM,
                "self.vsmall.2c"));
    }

    BigDecimal ledgerSum(String bizNo, String bizType, String account, String direction) {
        return ledger.journalsByBiz(bizType, bizNo).stream()
                .flatMap(j -> j.postings().stream())
                .filter(p -> p.accountCode().equals(account) && p.direction().equals(direction))
                .map(p -> p.amount().amount())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** 每张凭证借贷平衡。 */
    void assertBalanced(String bizNo) {
        for (var j : ledger.journalsByBiz(null, bizNo)) {
            BigDecimal d = BigDecimal.ZERO;
            BigDecimal c = BigDecimal.ZERO;
            for (var p : j.postings()) {
                if ("D".equals(p.direction())) {
                    d = d.add(p.amount().amount());
                } else {
                    c = c.add(p.amount().amount());
                }
            }
            assertThat(d).as(j.journalNo() + " " + j.bizType()).isEqualByComparingTo(c);
        }
    }

    /** 按可退余额整单退款（行全部组件 + 运费组件），构造售后退款事件。 */
    com.yuanyuan.events.aftersale.AftersaleRefunded fullRefund(String orderNo, String aftersaleNo) {
        var view = tradeInternal.getRefundable(orderNo);
        List<com.yuanyuan.events.aftersale.RefundedItem> items = new ArrayList<>();
        Money total = Money.zero();
        for (var line : view.lines()) {
            List<com.yuanyuan.events.aftersale.RefundSplitBrief> splits = line.components().stream()
                    .map(c -> new com.yuanyuan.events.aftersale.RefundSplitBrief(
                            line.itemId(), c.component().name(), c.sourceId(), c.bearer(), c.balance()))
                    .toList();
            items.add(new com.yuanyuan.events.aftersale.RefundedItem(
                    line.itemId(),
                    0L,
                    0L,
                    line.itemType().name(),
                    new com.yuanyuan.common.Quantity(line.quantity()
                            .value()
                            .subtract(line.refundedQuantity().value())),
                    line.balance(),
                    true,
                    splits));
            total = total.plus(line.balance());
        }
        List<com.yuanyuan.events.aftersale.RefundSplitBrief> freight = view.freight().components().stream()
                .map(c -> new com.yuanyuan.events.aftersale.RefundSplitBrief(
                        0L, c.component().name(), c.sourceId(), c.bearer(), c.balance()))
                .toList();
        for (var f : freight) {
            total = total.plus(f.amount());
        }
        return new com.yuanyuan.events.aftersale.AftersaleRefunded(
                UUID.randomUUID().toString(),
                aftersaleNo,
                Instant.now(),
                aftersaleNo,
                orderNo,
                view.parentOrderNo(),
                Long.parseLong(buyerId),
                1L,
                "RF" + aftersaleNo,
                total,
                view.freight().balance(),
                Money.zero(),
                freight,
                Money.zero(),
                Money.zero(),
                Money.zero(),
                "SELLER",
                false,
                items,
                List.of(),
                null,
                null,
                false,
                null,
                false,
                "self.vsmall.2c");
    }

    @Test
    @Order(20)
    void paidOrderIsFulfilledShippedRecognizedAndCompleted() throws Exception {
        tax.estimated = false;
        fulfillment.reset();
        String orderNo = paidOrder(addressId, OFFER_B);
        // 支付成功后（OrderPaid 监听）建履约单：收件信息、行、重量与危险品等级来自下单快照
        var cmd = org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(15))
                .until(
                        () -> fulfillment.fulfilled.stream()
                                .filter(c -> c.orderNo().equals(orderNo))
                                .findFirst(),
                        java.util.Optional::isPresent)
                .orElseThrow();
        assertThat(cmd.shipTo().state()).isEqualTo("TX");
        assertThat(cmd.addressVersion()).isEqualTo(1);
        assertThat(cmd.lines()).extracting(l -> l.title()).contains("HEPA Filter");
        assertThat(cmd.toString()).doesNotContain("1 Main St");
        JsonNode detail = body(buyer.get("/api/buyer/v1/orders/" + orderNo));
        assertThat(detail.get("actions").toString())
                .contains("CANCEL_AFTER_PAY")
                .contains("MODIFY_ADDRESS");

        // 付款凭证入账即建收入确认台账；发货转收入（默认 SHIPPED）
        await().atMost(Duration.ofSeconds(10)).until(() -> ledger.revenueRecognition(orderNo) != null);
        var before = ledger.revenueRecognition(orderNo);
        assertThat(before.recognized().isZero()).isTrue();
        assertThat(before.point()).isNull();
        ship(orderNo);
        await().atMost(Duration.ofSeconds(20)).until(() -> "SHIPPED".equals(orderStatus(orderNo)));
        await().atMost(Duration.ofSeconds(10))
                .until(() -> ledger.revenueRecognition(orderNo).recognizedAt() != null);
        var rec = ledger.revenueRecognition(orderNo);
        assertThat(rec.point()).isEqualTo(com.yuanyuan.settlement.api.RecognitionPoint.SHIPPED);
        assertThat(rec.recognized()).isEqualTo(before.deferredBooked());
        assertThat(rec.deferredBalance().isZero()).isTrue();
        assertThat(ledgerSum(orderNo, "REVENUE", "SELF_REVENUE", "C"))
                .isEqualByComparingTo(before.deferredBooked().amount());
        assertThat(ledgerSum(orderNo, "REVENUE", "DEFERRED_REVENUE", "D"))
                .isEqualByComparingTo(before.deferredBooked().amount());
        assertBalanced(orderNo);
        JsonNode adminRec = body(admin.get("/api/admin/v1/settlement/ledger/revenue-recognition?orderNo=" + orderNo));
        assertThat(adminRec.get("point").asString()).isEqualTo("SHIPPED");
        assertThat(jdbc.sql("SELECT auto_complete_at IS NOT NULL FROM trade_order WHERE order_no = ?")
                        .param(orderNo)
                        .query(Boolean.class)
                        .single())
                .isTrue();
        assertThat(body(buyer.get("/api/buyer/v1/orders/" + orderNo))
                        .get("actions")
                        .toString())
                .doesNotContain("CANCEL_AFTER_PAY");

        // 签收：行级签收时间、截止时间 = min(当前, 签收 + 7 天)
        Instant delivered = Instant.now();
        List<Long> itemIds = jdbc.sql("SELECT item_id FROM order_item WHERE order_no = ?")
                .param(orderNo)
                .query(Long.class)
                .list();
        publish(new com.yuanyuan.events.fulfillment.PackageDelivered(
                UUID.randomUUID().toString(),
                "PK" + orderNo,
                delivered,
                orderNo,
                Long.parseLong(buyerId),
                "DO" + orderNo,
                "PK" + orderNo,
                itemIds,
                delivered,
                "self.vsmall.2c"));
        publish(new com.yuanyuan.events.fulfillment.OrderDelivered(
                UUID.randomUUID().toString(),
                orderNo,
                delivered,
                orderNo,
                parentOf(orderNo),
                Long.parseLong(buyerId),
                1L,
                delivered,
                "self.vsmall.2c",
                null));
        await().atMost(Duration.ofSeconds(10))
                .until(() -> jdbc.sql("SELECT COUNT(*) FROM order_item WHERE order_no = ? AND signed_at IS NOT NULL")
                                .param(orderNo)
                                .query(Long.class)
                                .single()
                        == itemIds.size());
        await().atMost(Duration.ofSeconds(10))
                .until(() -> "Delivered"
                        .equals(body(buyer.get("/api/buyer/v1/orders/" + orderNo))
                                .get("statusText")
                                .asString()));

        // 物流异常暂停 → 到期也不完成；轨迹恢复解除；售后暂停（同步接口）同理
        publish(new com.yuanyuan.events.fulfillment.LogisticsException(
                UUID.randomUUID().toString(),
                "PK" + orderNo,
                Instant.now(),
                orderNo,
                Long.parseLong(buyerId),
                "DO" + orderNo,
                "PK" + orderNo,
                "failure",
                "Address issue",
                "self.vsmall.2c"));
        await().atMost(Duration.ofSeconds(10))
                .until(() -> jdbc.sql("SELECT auto_complete_held FROM trade_order WHERE order_no = ?")
                                .param(orderNo)
                                .query(Integer.class)
                                .single()
                        == 1);
        jdbc.sql("UPDATE trade_order SET auto_complete_at = ? WHERE order_no = ?")
                .params(java.sql.Timestamp.from(Instant.now().minusSeconds(60)), orderNo)
                .update();
        assertThat((Boolean) tx.execute(s -> completion.completeIfDue(orderNo))).isFalse();
        publish(new com.yuanyuan.events.fulfillment.PackageTrackingRecovered(
                UUID.randomUUID().toString(),
                "PK" + orderNo,
                Instant.now(),
                orderNo,
                "PK" + orderNo,
                "self.vsmall.2c"));
        await().atMost(Duration.ofSeconds(10))
                .until(() -> jdbc.sql("SELECT auto_complete_held FROM trade_order WHERE order_no = ?")
                                .param(orderNo)
                                .query(Integer.class)
                                .single()
                        == 0);
        assertThat(tradeInternal.pauseAutoComplete(
                        orderNo, com.yuanyuan.trade.api.AutoCompleteHoldReason.AFTERSALE, "AS-HOLD"))
                .isTrue();
        assertThat(tradeInternal.pauseAutoComplete(
                        orderNo, com.yuanyuan.trade.api.AutoCompleteHoldReason.AFTERSALE, "AS-HOLD"))
                .isTrue();
        jdbc.sql("UPDATE trade_order SET auto_complete_at = ? WHERE order_no = ?")
                .params(java.sql.Timestamp.from(Instant.now().minusSeconds(60)), orderNo)
                .update();
        assertThat(completion.due(500)).doesNotContain(orderNo);
        tradeInternal.resumeAutoComplete(orderNo, com.yuanyuan.trade.api.AutoCompleteHoldReason.AFTERSALE, "AS-HOLD");
        // 解除后至少再等 3 天
        assertThat(jdbc.sql(
                                "SELECT auto_complete_at > UTC_TIMESTAMP(3) + INTERVAL 2 DAY FROM trade_order WHERE order_no = ?")
                        .param(orderNo)
                        .query(Boolean.class)
                        .single())
                .isTrue();
        jdbc.sql("UPDATE trade_order SET auto_complete_at = ? WHERE order_no = ?")
                .params(java.sql.Timestamp.from(Instant.now().minusSeconds(60)), orderNo)
                .update();
        assertThat(completion.due(500)).contains(orderNo);
        assertThat((Boolean) tx.execute(s -> completion.completeIfDue(orderNo))).isTrue();
        assertThat(orderStatus(orderNo)).isEqualTo("COMPLETED");
        assertThat(jdbc.sql("SELECT complete_type FROM trade_order WHERE order_no = ?")
                        .param(orderNo)
                        .query(String.class)
                        .single())
                .isEqualTo("DELIVERED_PLUS_N");
        assertThat(events.of(com.yuanyuan.events.trade.OrderCompleted.class))
                .anyMatch(e -> e.bizNo().equals(orderNo));
        // 完成后不能再暂停
        assertThat(tradeInternal.pauseAutoComplete(
                        orderNo, com.yuanyuan.trade.api.AutoCompleteHoldReason.AFTERSALE, "AS-LATE"))
                .isFalse();

        // 售后快照与可退余额；完成后整单退款：主状态不变、refund_status = FULL，结算冲收入
        var snapshot = tradeInternal.getOrderForAftersale(orderNo, List.of());
        assertThat(snapshot.items()).allMatch(i -> i.signedAt() != null && i.shippedAt() != null);
        assertThat(snapshot.status()).isEqualTo(com.yuanyuan.trade.api.OrderStatus.COMPLETED);
        var refund = fullRefund(orderNo, "AS" + orderNo);
        publish(refund);
        await().atMost(Duration.ofSeconds(10))
                .until(() -> "FULL"
                        .equals(jdbc.sql("SELECT refund_status FROM trade_order WHERE order_no = ?")
                                .param(orderNo)
                                .query(String.class)
                                .single()));
        assertThat(orderStatus(orderNo)).isEqualTo("COMPLETED");
        assertThat(tradeInternal.getRefundable(orderNo).lines())
                .allMatch(l -> l.balance().isZero());
        await().atMost(Duration.ofSeconds(10))
                .until(() -> ledger.revenueRecognition(orderNo)
                        .refundedAfterRecognition()
                        .isPositive());
        assertThat(ledgerSum(orderNo, "REFUND", "REFUND_SUSPENSE", "C"))
                .isEqualByComparingTo(refund.refundTotal().amount());
        assertThat(ledgerSum(orderNo, "REFUND", "DEFERRED_REVENUE", "D")).isEqualByComparingTo("0");
        assertBalanced(orderNo);
        await().atMost(Duration.ofSeconds(10)).until(() -> tax.reversed.contains("RFAS" + orderNo + "@" + orderNo));
        // 重复投递退款事件：幂等
        publish(refund);
        Thread.sleep(300);
        assertThat(jdbc.sql("SELECT COUNT(DISTINCT biz_no) FROM order_refund_detail WHERE order_no = ?")
                        .param(orderNo)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
    }

    @Test
    @Order(21)
    void cancelAfterPayRequestsAftersaleAndFullRefundClosesBeforeShipping() throws Exception {
        String orderNo = paidOrder(addressId, OFFER_B);
        HttpResponse<String> cancel =
                buyer.post("/api/buyer/v1/orders/" + orderNo + "/cancel", "{\"reason\":\"Changed mind\"}");
        assertThat(cancel.statusCode()).as(cancel.body()).isEqualTo(204);
        var requested = events.of(com.yuanyuan.events.trade.OrderCancelRequested.class).stream()
                .filter(e -> e.orderNo().equals(orderNo))
                .toList();
        assertThat(requested).hasSize(1);
        assertThat(requested.getFirst().reason()).isEqualTo("BUYER_CANCEL_IN_COOLING");
        assertThat(requested.getFirst().itemIds()).isNotEmpty();
        // 幂等；详情显示取消请求、按钮不可再点
        assertThat(buyer.post("/api/buyer/v1/orders/" + orderNo + "/cancel", "{}")
                        .statusCode())
                .isEqualTo(204);
        assertThat(events.of(com.yuanyuan.events.trade.OrderCancelRequested.class).stream()
                        .filter(e -> e.orderNo().equals(orderNo))
                        .count())
                .isEqualTo(1);
        JsonNode detail = body(buyer.get("/api/buyer/v1/orders/" + orderNo));
        assertThat(detail.get("subText").asString()).isEqualTo("Cancellation requested");
        // 买家看到“取消处理中”、尚未退款（变更 iteration-5 #742 #743）
        assertThat(detail.get("progress").asString()).isEqualTo("CANCELLATION_IN_PROGRESS");
        assertThat(detail.get("refundedAmount").get("amount").asString()).isEqualTo("0.00");
        assertThat(detail.get("returningToSender").asBoolean()).isFalse();

        // 售后拦截成功后全额退款：交付前 → CLOSED（ALL_REFUNDED），结算冲合同负债
        await().atMost(Duration.ofSeconds(10)).until(() -> ledger.revenueRecognition(orderNo) != null);
        var refund = fullRefund(orderNo, "AS" + orderNo);
        publish(refund);
        await().atMost(Duration.ofSeconds(10)).until(() -> "CLOSED".equals(orderStatus(orderNo)));
        assertThat(jdbc.sql("SELECT close_reason FROM trade_order WHERE order_no = ?")
                        .param(orderNo)
                        .query(String.class)
                        .single())
                .isEqualTo("ALL_REFUNDED");
        assertThat(events.of(OrderClosed.class)).anyMatch(e -> e.bizNo().equals(orderNo) && e.wasPaid());
        // 退完后：已退金额 = 实付、行上已退件数（变更 iteration-5 #742）
        JsonNode closed = body(buyer.get("/api/buyer/v1/orders/" + orderNo));
        assertThat(new BigDecimal(closed.get("refundedAmount").get("amount").asString()))
                .isEqualByComparingTo(new BigDecimal(
                        closed.get("price").get("payAmount").get("amount").asString()));
        assertThat(closed.get("lines").get(0).get("refundedQuantity").asString())
                .isEqualTo(closed.get("lines").get(0).get("quantity").asString());
        await().atMost(Duration.ofSeconds(10))
                .until(() ->
                        ledger.revenueRecognition(orderNo).deferredBalance().isZero());
        assertThat(ledgerSum(orderNo, "REFUND", "DEFERRED_REVENUE", "D")).isPositive();
        assertThat(ledgerSum(orderNo, "REFUND", "SELF_REVENUE", "D")).isEqualByComparingTo("0");
        assertBalanced(orderNo);
        // 退完后再发货（禁止组合）：不覆盖关单
        ship(orderNo);
        Thread.sleep(500);
        assertThat(orderStatus(orderNo)).isEqualTo("CLOSED");
    }

    @Test
    @Order(22)
    void addressChangeRefundsTaxDifferenceAndBooksAdjustment() throws Exception {
        tax.stateRates.put("OR", BigDecimal.ZERO);
        String orAddress = createAddress(buyer, "OR", "97201", "Portland");
        String orderNo = paidOrder(addressId, OFFER_B);
        String parent = parentOf(orderNo);
        BigDecimal taxPaid = jdbc.sql("SELECT tax_amount FROM trade_order WHERE order_no = ?")
                .param(orderNo)
                .query(BigDecimal.class)
                .single();
        JsonNode preview = body(
                buyer.get("/api/buyer/v1/orders/parents/" + parent + "/address-change/preview?addressId=" + orAddress));
        assertThat(preview.get("modifiable").asBoolean()).as(preview.toString()).isTrue();
        assertThat(preview.get("refundAmount").get("amount").asString()).isEqualTo(taxPaid.toPlainString());
        assertThat(preview.get("addressVersion").asInt()).isEqualTo(1);
        assertThat(preview.get("remainingChanges").asInt()).isEqualTo(2);

        HttpResponse<String> changed = buyer.send(
                "POST",
                "/api/buyer/v1/orders/parents/" + parent + "/address-change",
                "{\"addressId\":\"" + orAddress + "\",\"expectedVersion\":1}",
                true);
        assertThat(changed.statusCode()).as(changed.body()).isEqualTo(200);
        JsonNode r = body(changed);
        String changeNo = r.get("changeNo").asString();
        assertThat(r.get("addressVersion").asInt()).isEqualTo(2);
        assertThat(r.get("refundNo").asString()).isEqualTo("RF" + changeNo);
        assertThat(fulfillment.receiverUpdates)
                .anyMatch(c -> c.orderNo().equals(orderNo)
                        && c.newVersion() == 2
                        && "OR".equals(c.shipTo().state()));
        assertThat(jdbc.sql("SELECT address_version FROM trade_order WHERE order_no = ?")
                        .param(orderNo)
                        .query(Integer.class)
                        .single())
                .isEqualTo(2);
        assertThat(payment.refunds.get("ADDRESS_CHANGE:" + changeNo).amount().amount())
                .isEqualByComparingTo(taxPaid);
        var changedEvent = events.of(com.yuanyuan.events.trade.OrderAddressChanged.class).stream()
                .filter(e -> e.changeNo().equals(changeNo))
                .findFirst()
                .orElseThrow();
        assertThat(changedEvent.newState()).isEqualTo("OR");
        assertThat(changedEvent.newZip3()).isEqualTo("972");
        assertThat(changedEvent.toString()).doesNotContain("Main St");
        await().atMost(Duration.ofSeconds(10)).until(() -> tax.adjusted.contains(changeNo + "@" + orderNo));
        // 地址密文、旧版本重试冲突
        assertThat(jdbc.sql("SELECT INSTR(new_receiver_enc, 'Portland') FROM order_address_change WHERE change_no = ?")
                        .param(changeNo)
                        .query(Integer.class)
                        .single())
                .isZero();
        HttpResponse<String> stale = buyer.send(
                "POST",
                "/api/buyer/v1/orders/parents/" + parent + "/address-change",
                "{\"addressId\":\"" + addressId + "\",\"expectedVersion\":1}",
                true);
        assertThat(body(stale).get("code").asString()).isEqualTo("TRADE_ADDRESS_VERSION_CONFLICT");

        // 差额退款成功：退款账本（TAX）、子单已退与资金状态、OrderAdjustmentRefunded、结算冲合同负债与应交税
        publish(new com.yuanyuan.events.payment.RefundSucceeded(
                UUID.randomUUID().toString(),
                changeNo,
                Instant.now(),
                "RF" + changeNo,
                "ADDRESS_CHANGE",
                "PAY" + parent,
                parent,
                "TXN-" + parent,
                Money.usd(taxPaid),
                "ONLINE",
                Instant.now(),
                "self.vsmall.2c"));
        await().atMost(Duration.ofSeconds(10))
                .until(() -> events.of(com.yuanyuan.events.trade.OrderAdjustmentRefunded.class).stream()
                        .anyMatch(e -> e.adjustNo().equals(changeNo)));
        // 测试的事件记录器在发布时（监听器事务提交前）就收到事件，账本要等事务提交才可见
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(jdbc.sql(
                                        "SELECT COALESCE(SUM(amount), 0) FROM order_refund_detail WHERE biz_no = ? AND component = 'TAX'")
                                .param(changeNo)
                                .query(BigDecimal.class)
                                .single())
                        .isEqualByComparingTo(taxPaid));
        assertThat(jdbc.sql("SELECT refund_status FROM order_address_change WHERE change_no = ?")
                        .param(changeNo)
                        .query(String.class)
                        .single())
                .isEqualTo("SUCCEEDED");
        assertThat(jdbc.sql("SELECT refund_status FROM trade_order WHERE order_no = ?")
                        .param(orderNo)
                        .query(String.class)
                        .single())
                .isEqualTo("PARTIAL");
        await().atMost(Duration.ofSeconds(10))
                .until(() -> ledgerSum(orderNo, "ADJUSTMENT", "SALES_TAX_PAYABLE", "D")
                                .compareTo(taxPaid)
                        == 0);
        assertThat(ledgerSum(orderNo, "ADJUSTMENT", "REFUND_SUSPENSE", "C")).isEqualByComparingTo(taxPaid);
        assertBalanced(orderNo);
        // 可退余额已扣除改地址差额
        var refundable = tradeInternal.getRefundable(orderNo);
        assertThat(refundable.orderRefunded().amount()).isEqualByComparingTo(taxPaid);

        // 已出库后不可改
        ship(orderNo);
        await().atMost(Duration.ofSeconds(20)).until(() -> "SHIPPED".equals(orderStatus(orderNo)));
        JsonNode locked = body(
                buyer.get("/api/buyer/v1/orders/parents/" + parent + "/address-change/preview?addressId=" + addressId));
        assertThat(locked.get("modifiable").asBoolean()).isFalse();
        tax.stateRates.clear();
    }

    @Test
    @Order(23)
    void opsOperationsAreCheckedAndAudited() throws Exception {
        // 待支付：强制关单
        JsonNode page = buyNow(addressId, OFFER_B);
        JsonNode unpaid = body(buyer.post(
                "/api/buyer/v1/checkout/sessions/" + page.get("sid").asString() + "/submit",
                submitBody(page.get("version").asLong(), submitToken(page), payOf(page), "tok_decline")));
        String unpaidOrder = unpaid.get("orderNos").get(0).asString();
        assertThat(body(admin.get("/api/admin/v1/orders/" + unpaidOrder))
                        .get("actions")
                        .toString())
                .contains("FORCE_CLOSE");
        assertThat(admin.post("/api/admin/v1/orders/" + unpaidOrder + "/force-close", "{}")
                        .statusCode())
                .isEqualTo(422);
        HttpResponse<String> closed =
                admin.post("/api/admin/v1/orders/" + unpaidOrder + "/force-close", "{\"reason\":\"Fraud suspected\"}");
        assertThat(closed.statusCode()).as(closed.body()).isEqualTo(204);
        assertThat(jdbc.sql("SELECT close_reason FROM trade_order WHERE order_no = ?")
                        .param(unpaidOrder)
                        .query(String.class)
                        .single())
                .isEqualTo("OPS_CLOSE");
        assertThat(jdbc.sql(
                                "SELECT COUNT(*) FROM operation_log WHERE action = 'trade.order.force_close' AND target_id = ?")
                        .param(unpaidOrder)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);

        // 已付款：客服代改地址（试算 + 原因 + 审计）与代取消
        String paid = paidOrder(addressId, OFFER_B);
        String parent = parentOf(paid);
        JsonNode adminDetail = body(admin.get("/api/admin/v1/orders/" + paid));
        assertThat(adminDetail.get("actions").toString())
                .contains("CANCEL_BY_OPS")
                .contains("MODIFY_ADDRESS");
        String receiver = "{\"name\":\"Ann Buyer\",\"phone\":\"+15125550100\",\"line1\":\"9 Elm St\","
                + "\"city\":\"Dallas\",\"state\":\"TX\",\"zip\":\"75201\"}";
        JsonNode opsPreview = body(admin.post(
                "/api/admin/v1/orders/parents/" + parent + "/address-change/preview",
                "{\"receiver\":" + receiver + "}"));
        assertThat(opsPreview.get("modifiable").asBoolean())
                .as(opsPreview.toString())
                .isTrue();
        HttpResponse<String> noReason = admin.post(
                "/api/admin/v1/orders/parents/" + parent + "/address-change",
                "{\"receiver\":" + receiver + ",\"expectedVersion\":1}");
        assertThat(body(noReason).get("code").asString()).isEqualTo("TRADE_ACTION_NOT_ALLOWED");
        HttpResponse<String> opsChange = admin.post(
                "/api/admin/v1/orders/parents/" + parent + "/address-change",
                "{\"receiver\":" + receiver + ",\"expectedVersion\":1,\"reason\":\"Buyer called\"}");
        assertThat(opsChange.statusCode()).as(opsChange.body()).isEqualTo(200);
        assertThat(body(opsChange).get("refundAmount").get("amount").asString()).isEqualTo("0.00");
        // 运营只录入地址：账号邮箱沿用原快照
        assertThat(jdbc.sql(
                                "SELECT JSON_UNQUOTE(JSON_EXTRACT(receiver_snapshot, '$.email')) FROM trade_order WHERE order_no = ?")
                        .param(paid)
                        .query(String.class)
                        .single())
                .isEqualTo("trade.buyer@example.test");
        assertThat(jdbc.sql(
                                "SELECT JSON_UNQUOTE(JSON_EXTRACT(receiver_snapshot, '$.line1')) FROM trade_order WHERE order_no = ?")
                        .param(paid)
                        .query(String.class)
                        .single())
                .isEqualTo("9 Elm St");
        assertThat(jdbc.sql(
                                "SELECT COUNT(*) FROM operation_log WHERE action = 'trade.order.change_address' AND target_id = ?")
                        .param(parent)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        HttpResponse<String> opsCancel =
                admin.post("/api/admin/v1/orders/" + paid + "/cancel", "{\"reason\":\"Buyer asked by phone\"}");
        assertThat(opsCancel.statusCode()).as(opsCancel.body()).isEqualTo(204);
        assertThat(events.of(com.yuanyuan.events.trade.OrderCancelRequested.class))
                .anyMatch(e -> e.orderNo().equals(paid) && "OPS_CANCEL".equals(e.reason()));

        // 已发货：延后完成与代为完成
        String shipped = paidOrder(addressId, OFFER_B);
        ship(shipped);
        await().atMost(Duration.ofSeconds(20)).until(() -> "SHIPPED".equals(orderStatus(shipped)));
        assertThat(body(admin.get("/api/admin/v1/orders/" + shipped))
                        .get("actions")
                        .toString())
                .contains("COMPLETE_BY_OPS")
                .contains("POSTPONE_COMPLETION");
        assertThat(admin.post(
                                "/api/admin/v1/orders/" + shipped + "/postpone-completion",
                                "{\"days\":60,\"reason\":\"Carrier delay\"}")
                        .statusCode())
                .isEqualTo(422);
        HttpResponse<String> postponed = admin.post(
                "/api/admin/v1/orders/" + shipped + "/postpone-completion",
                "{\"days\":3,\"reason\":\"Carrier delay\"}");
        assertThat(postponed.statusCode()).as(postponed.body()).isEqualTo(204);
        assertThat(jdbc.sql("SELECT postpone_count FROM trade_order WHERE order_no = ?")
                        .param(shipped)
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);
        HttpResponse<String> completed =
                admin.post("/api/admin/v1/orders/" + shipped + "/complete", "{\"reason\":\"Buyer confirmed\"}");
        assertThat(completed.statusCode()).as(completed.body()).isEqualTo(204);
        assertThat(jdbc.sql("SELECT complete_type FROM trade_order WHERE order_no = ?")
                        .param(shipped)
                        .query(String.class)
                        .single())
                .isEqualTo("OPS");
        JsonNode logs = body(admin.get("/api/admin/v1/orders/" + shipped + "/logs"));
        assertThat(logs.toString()).contains("POSTPONE_COMPLETION").contains("OPS_COMPLETE");
    }

    @Test
    @Order(24)
    void consistencyCheckRecordsForbiddenCombinations() throws Exception {
        String orderNo = paidOrder(addressId, OFFER_B);
        // 人为制造禁止组合 4（refund_status 与退款账本不一致）
        jdbc.sql("UPDATE trade_order SET refund_status = 'FULL', updated_at = UTC_TIMESTAMP(3) WHERE order_no = ?")
                .param(orderNo)
                .update();
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("America/Los_Angeles"));
        Map<Integer, Integer> hits = consistency.run(today);
        assertThat(hits).containsKey(4);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM consistency_diff WHERE order_no = ? AND check_no = 4")
                        .param(orderNo)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        // 重跑幂等
        consistency.run(today);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM consistency_diff WHERE order_no = ?")
                        .param(orderNo)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        jdbc.sql("UPDATE trade_order SET refund_status = 'NONE' WHERE order_no = ?")
                .param(orderNo)
                .update();
    }

    @Autowired
    com.yuanyuan.trade.application.order.RefundLedger refundLedger;

    /**
     * 同一子单的两笔退款并发写账本（review 修复）：A 写完未提交时 B 开始写。B 必须等 A 提交后再校验与回写，
     * refunded_amount = 账本合计（未加子单行锁时 B 以旧合计覆盖，丢失 A 的已退金额）。
     */
    @Test
    @Order(25)
    void concurrentRefundsOnOneOrderAreSerializedByTheLedger() throws Exception {
        String orderNo = paidOrder(addressId, OFFER_B);
        long itemId = jdbc.sql("SELECT item_id FROM order_item WHERE order_no = ? AND item_type = 'GOODS'")
                .param(orderNo)
                .query(Long.class)
                .single();
        java.util.function.Function<String, List<com.yuanyuan.trade.application.order.RefundLedger.Entry>> entry =
                amount -> List.of(new com.yuanyuan.trade.application.order.RefundLedger.Entry(
                        itemId, "ITEM_PRICE", "", null, new BigDecimal(amount), BigDecimal.ZERO));
        java.util.concurrent.CountDownLatch aWritten = new java.util.concurrent.CountDownLatch(1);
        java.time.LocalDateTime now = java.time.LocalDateTime.now(java.time.ZoneOffset.UTC);
        Thread a = Thread.ofPlatform()
                .start(() -> tx.executeWithoutResult(s -> {
                    refundLedger.record(orderNo, "AFTERSALE", "AS-A-" + orderNo, "RA", entry.apply("1.00"), now);
                    aWritten.countDown();
                    try {
                        Thread.sleep(800); // A 持有未提交的写入，B 此时开始
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }));
        assertThat(aWritten.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        tx.executeWithoutResult(
                s -> refundLedger.record(orderNo, "AFTERSALE", "AS-B-" + orderNo, "RB", entry.apply("2.00"), now));
        a.join();
        assertThat(jdbc.sql("SELECT refunded_amount FROM trade_order WHERE order_no = ?")
                        .param(orderNo)
                        .query(BigDecimal.class)
                        .single())
                .isEqualByComparingTo("3.00");
        assertThat(jdbc.sql("SELECT refund_status FROM trade_order WHERE order_no = ?")
                        .param(orderNo)
                        .query(String.class)
                        .single())
                .isEqualTo("PARTIAL");
    }

    // ---------------------------------------------------------------- 交易缺陷修复（iteration-4 #280–#289）

    static final long OFFER_MAIN_X = 7401L; // 只在奥克兰仓（1）有货
    static final long OFFER_GIFT_FAR = 7402L; // 赠品，只在第二个仓（2）有货
    static final long OFFER_GIFT_NEAR = 7403L; // 赠品，只在奥克兰仓有货

    @Autowired
    com.yuanyuan.trade.api.CartApi carts;

    /**
     * 真实库存（不经 SwitchableStock 的多仓模拟）+ 第二个仓：主商品只在主仓、赠品只在第二个仓。
     * 修复前计价把赠品并入主商品分组，sourceAndLock 把赠品分到第二个仓，提交恒为 TRADE_PRICE_CHANGED（#252）；
     * 修复后计价就把赠品单独成组（子单金额 0），提交一次成功，子单与分配一致。
     * 后两段依赖预演缓存（5 分钟，按“商家 + 邮编前 3 位 + 行”）：确认后清空赠品库存，提交时计价仍按确认时的预演分组、
     * 实际预占只缺赠品——模拟“确认后赠品被别人买光”。
     */
    @Test
    @Order(26)
    void giftOnlyInAnotherWarehouseShipsSeparatelyAndDroppedGiftsKeepAmountsConsistent() throws Exception {
        jdbc.sql(
                        "INSERT INTO warehouse (id, seller_id, code, name, type, operator_type, country, state, city, postal_code,"
                                + " address_line1, timezone, cutoff_time, handling_days, capabilities, priority, is_default, status,"
                                + " created_at, updated_at) VALUES (2, 1, 'EWR9', 'Newark Gift Center', 'SELF_OPERATED', 'PLATFORM',"
                                + " 'US', 'NJ', 'Newark', '07114', '1 Gift Way', 'America/New_York', '14:00:00', 1, JSON_ARRAY(), 50,"
                                + " 0, 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .update();
        catalog.put(new TradeTestCatalog.Item(OFFER_MAIN_X, 8401L, 9401L, "Desk Lamp", "30.00", "Black"));
        catalog.put(new TradeTestCatalog.Item(OFFER_GIFT_FAR, 8402L, 9402L, "Lamp Bulb", "5.00", "Warm"));
        catalog.put(new TradeTestCatalog.Item(OFFER_GIFT_NEAR, 8403L, 9403L, "Lamp Cloth", "5.00", "Grey"));
        insertStock(OFFER_MAIN_X, 1L, 100);
        insertStock(OFFER_GIFT_FAR, 2L, 100);
        insertStock(OFFER_GIFT_NEAR, 1L, 100);

        promotion.giftOfferId = OFFER_GIFT_FAR;
        try {
            // A：赠品单独成组，一次提交成功
            JsonNode page = buyNow(caAddressId, OFFER_MAIN_X);
            assertThat(component(page, "submitBar")
                            .get("data")
                            .get("orderCount")
                            .asInt())
                    .isEqualTo(2);
            HttpResponse<String> submitted = buyer.post(
                    "/api/buyer/v1/checkout/sessions/" + page.get("sid").asString() + "/submit",
                    submitBody(page.get("version").asLong(), submitToken(page), payOf(page), "tok_success"));
            assertThat(submitted.statusCode()).as(submitted.body()).isEqualTo(200);
            String parent = body(submitted).get("parentOrderNo").asString();
            assertThat(body(submitted).get("orderNos")).hasSize(2);
            String giftOrder = jdbc.sql(
                            "SELECT i.order_no FROM order_item i JOIN trade_order o ON o.order_no = i.order_no"
                                    + " WHERE o.parent_order_no = ? AND i.item_type = 'GIFT'")
                    .param(parent)
                    .query(String.class)
                    .single();
            Map<String, Object> gift = jdbc.sql(
                            "SELECT warehouse_id, item_amount, discount_amount, freight_amount, tax_amount, pay_amount"
                                    + " FROM trade_order WHERE order_no = ?")
                    .param(giftOrder)
                    .query()
                    .singleRow();
            assertThat(((Number) gift.get("warehouse_id")).longValue()).isEqualTo(2L);
            assertThat((BigDecimal) gift.get("item_amount")).isEqualByComparingTo("5.00");
            assertThat((BigDecimal) gift.get("discount_amount")).isEqualByComparingTo("5.00");
            assertThat((BigDecimal) gift.get("freight_amount")).isEqualByComparingTo("0");
            assertThat((BigDecimal) gift.get("pay_amount")).isEqualByComparingTo("0");
            // 库存分配与子单一致：赠品分在第二个仓、记在赠品子单下
            assertThat(jdbc.sql("SELECT warehouse_id FROM order_allocation WHERE order_no = ?")
                            .param(giftOrder)
                            .query(Long.class)
                            .single())
                    .isEqualTo(2L);
            assertAmountsConsistent(parent);
            // 付款后 0 元赠品子单走完下游：两张子单都待发货、各发 OrderPaid、赠品分配扣减、确认邮件一封，
            // 结算对全零子单不出凭证但建收入确认台账行（#287），所有监听都已完成（无反复重投）
            publishPaid(parent, total(parent));
            await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
                assertThat(events.of(OrderPaid.class).stream()
                                .filter(e -> e.parentOrderNo().equals(parent))
                                .count())
                        .isEqualTo(2);
                assertThat(jdbc.sql("SELECT status FROM trade_order WHERE parent_order_no = ?")
                                .param(parent)
                                .query(String.class)
                                .list())
                        .containsOnly("WAIT_SHIP");
                assertThat(jdbc.sql("SELECT status FROM order_allocation WHERE order_no = ?")
                                .param(giftOrder)
                                .query(String.class)
                                .single())
                        .isEqualTo("DEDUCTED");
                assertThat(jdbc.sql("SELECT COUNT(*) FROM ledger_revenue_recognition WHERE order_no = ?")
                                .param(giftOrder)
                                .query(Long.class)
                                .single())
                        .isEqualTo(1L);
                assertThat(jdbc.sql("SELECT COUNT(*) FROM EVENT_PUBLICATION WHERE completion_date IS NULL"
                                        + " AND serialized_event LIKE ?")
                                .param("%" + parent + "%")
                                .query(Long.class)
                                .single())
                        .isZero();
                assertThat(mail.sent.stream()
                                .filter(m -> m.subject().equals("Order confirmed: " + parent))
                                .count())
                        .isEqualTo(1);
            });

            // B：确认后第二个仓赠品售罄 → 只缺赠品，赠品分组整组放弃，不建空子单
            JsonNode again = buyNow(caAddressId, OFFER_MAIN_X);
            assertThat(component(again, "submitBar")
                            .get("data")
                            .get("orderCount")
                            .asInt())
                    .isEqualTo(2);
            setAvailable(OFFER_GIFT_FAR, 2L, 0);
            HttpResponse<String> dropped = buyer.post(
                    "/api/buyer/v1/checkout/sessions/" + again.get("sid").asString() + "/submit",
                    submitBody(again.get("version").asLong(), submitToken(again), payOf(again), "tok_success"));
            assertThat(dropped.statusCode()).as(dropped.body()).isEqualTo(200);
            String droppedParent = body(dropped).get("parentOrderNo").asString();
            assertThat(body(dropped).get("orderNos")).hasSize(1);
            assertThat(jdbc.sql("SELECT COUNT(*) FROM trade_order WHERE parent_order_no = ?")
                            .param(droppedParent)
                            .query(Long.class)
                            .single())
                    .isEqualTo(1L);
            assertThat(events.of(OrderCreated.class).stream()
                            .filter(e -> e.bizNo().equals(droppedParent))
                            .findFirst()
                            .orElseThrow()
                            .orderNos())
                    .hasSize(1);
            assertAmountsConsistent(droppedParent);
        } finally {
            promotion.giftOfferId = null;
        }

        // C：赠品与主商品同仓，确认后售罄 → 赠品行不落单，子单金额不再含赠品原价与 GIFT_PROMO（#253）
        promotion.giftOfferId = OFFER_GIFT_NEAR;
        try {
            JsonNode page = buyNow(caAddressId, OFFER_MAIN_X);
            assertThat(component(page, "submitBar")
                            .get("data")
                            .get("orderCount")
                            .asInt())
                    .isEqualTo(1);
            setAvailable(OFFER_GIFT_NEAR, 1L, 0);
            HttpResponse<String> r = buyer.post(
                    "/api/buyer/v1/checkout/sessions/" + page.get("sid").asString() + "/submit",
                    submitBody(page.get("version").asLong(), submitToken(page), payOf(page), "tok_success"));
            assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
            String parent = body(r).get("parentOrderNo").asString();
            assertThat(jdbc.sql("SELECT COUNT(*) FROM order_item i JOIN trade_order o ON o.order_no = i.order_no"
                                    + " WHERE o.parent_order_no = ? AND i.item_type = 'GIFT'")
                            .param(parent)
                            .query(Long.class)
                            .single())
                    .isZero();
            Map<String, Object> o = jdbc.sql(
                            "SELECT item_amount, discount_amount FROM trade_order WHERE parent_order_no = ?")
                    .param(parent)
                    .query()
                    .singleRow();
            assertThat((BigDecimal) o.get("item_amount")).isEqualByComparingTo("30.00");
            assertThat((BigDecimal) o.get("discount_amount")).isEqualByComparingTo("0");
            assertThat(jdbc.sql("SELECT total_item_amount FROM parent_order WHERE parent_order_no = ?")
                            .param(parent)
                            .query(BigDecimal.class)
                            .single())
                    .isEqualByComparingTo("30.00");
            assertAmountsConsistent(parent);
        } finally {
            promotion.giftOfferId = null;
        }
    }

    /** 同一买家多个设备同时加购同一商品：写回按 cart_meta.version 条件更新串行化，冲突重试，不丢失任何一次加购（#284）。 */
    @Test
    @Order(27)
    void concurrentCartAddsAreSerializedByVersion() throws Exception {
        long user = Long.parseLong(buyerId);
        com.yuanyuan.trade.api.CartApi.CartOwner owner = new com.yuanyuan.trade.api.CartApi.CartOwner(user, null);
        int threads = 4;
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger ok = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger conflicts = new java.util.concurrent.atomic.AtomicInteger();
        List<Thread> workers = new ArrayList<>();
        BigDecimal before = cartQuantity(user, OFFER_MAIN_X);
        for (int i = 0; i < threads; i++) {
            workers.add(Thread.ofPlatform().start(() -> {
                try {
                    start.await();
                    carts.add(
                            owner,
                            new com.yuanyuan.trade.api.CartApi.AddCartItemCommand(
                                    OFFER_MAIN_X, null, List.of(), com.yuanyuan.common.Quantity.ONE, Map.of()));
                    ok.incrementAndGet();
                } catch (com.yuanyuan.common.BizException e) {
                    conflicts.incrementAndGet(); // 5 次重试仍冲突：COMMON_CONFLICT，买家重试即可
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
        }
        start.countDown();
        for (Thread t : workers) {
            t.join();
        }
        assertThat(ok.get() + conflicts.get()).isEqualTo(threads);
        assertThat(ok.get()).isPositive();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM cart_item WHERE user_id = ? AND offer_id = ?")
                        .params(user, OFFER_MAIN_X)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        // 每次成功的加购都体现在数量上（修复前并发写回以后写者为准，数量会少）
        assertThat(cartQuantity(user, OFFER_MAIN_X)).isEqualByComparingTo(before.add(BigDecimal.valueOf(ok.get())));

        // 确定性复现：事务 A 读到购物车后，另一个设备加购并提交；A 再按旧快照写回必须被拒绝（修复前会覆盖掉对方的加购）
        BigDecimal beforeRace = cartQuantity(user, OFFER_MAIN_X);
        tx.executeWithoutResult(s -> {
            com.yuanyuan.trade.application.cart.CartModel snapshot = cartStores.loadUser(user);
            Thread other = Thread.ofPlatform()
                    .start(() -> carts.add(
                            owner,
                            new com.yuanyuan.trade.api.CartApi.AddCartItemCommand(
                                    OFFER_MAIN_X, null, List.of(), com.yuanyuan.common.Quantity.ONE, Map.of())));
            try {
                other.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            com.yuanyuan.trade.application.cart.CartModel stale = snapshot.copy();
            stale.lines.forEach(l -> l.quantity = l.quantity.plus(com.yuanyuan.common.Quantity.ONE));
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> cartStores.saveUser(user, snapshot, stale))
                    .hasMessage("cart version changed");
            s.setRollbackOnly();
        });
        assertThat(cartQuantity(user, OFFER_MAIN_X)).isEqualByComparingTo(beforeRace.add(BigDecimal.ONE));
    }

    @Autowired
    com.yuanyuan.trade.application.cart.CartStores cartStores;

    BigDecimal cartQuantity(long user, long offer) {
        return jdbc.sql("SELECT COALESCE(SUM(quantity), 0) FROM cart_item WHERE user_id = ? AND offer_id = ?")
                .params(user, offer)
                .query(BigDecimal.class)
                .single();
    }

    static final long OFFER_TWO_WAREHOUSES = 7404L; // 奥克兰仓与第二个仓（Order 26 建的 EWR9）都有货
    static final long OFFER_TWO_WAREHOUSES_SLOW = 7405L; // 同上，Order 29 用（独立的预演缓存条目）

    /**
     * 提交时只换了仓、买家看得到的金额与预计送达都没变（iteration-2 #86 → iteration-4 #330）：不再回滚让买家重新确认，
     * 按重算结果直接落单，子单落在实际预占的仓。确认后把仓 1 清空模拟“库存在确认后变化”。
     */
    @Test
    @Order(28)
    void warehouseSwitchWithSameAmountsAndDeliveryPlacesDirectly() throws Exception {
        catalog.put(new TradeTestCatalog.Item(OFFER_TWO_WAREHOUSES, 8404L, 9404L, "Desk Fan", "40.00", "White"));
        insertStock(OFFER_TWO_WAREHOUSES, 1L, 100);
        insertStock(OFFER_TWO_WAREHOUSES, 2L, 100);
        JsonNode page = buyNow(caAddressId, OFFER_TWO_WAREHOUSES);
        String sid = page.get("sid").asString();
        setAvailable(OFFER_TWO_WAREHOUSES, 1L, 0);

        HttpResponse<String> ok = buyer.post(
                "/api/buyer/v1/checkout/sessions/" + sid + "/submit",
                submitBody(page.get("version").asLong(), submitToken(page), payOf(page), "tok_success"));
        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(200);
        String parent = body(ok).get("parentOrderNo").asString();
        assertThat(jdbc.sql("SELECT warehouse_id FROM trade_order WHERE parent_order_no = ?")
                        .param(parent)
                        .query(Long.class)
                        .single())
                .isEqualTo(2L);
        assertThat(new BigDecimal(body(ok).get("payAmount").get("amount").asString()))
                .isEqualByComparingTo(new BigDecimal(payOf(page)));
        assertAmountsConsistent(parent);
    }

    /**
     * 换仓后预计送达变了（仓 2 多 4 天在途）：仍回滚并要求重新确认（TRADE_PRICE_CHANGED，GROUP_CHANGED），
     * 结算变化提示同样的英文（price.change.GROUP_CHANGED，#291）；买家立即用新 token 重新提交成功（预演缓存已清，#295）。
     */
    @Test
    @Order(29)
    void warehouseSwitchThatChangesDeliveryRequiresReconfirmation() throws Exception {
        catalog.put(new TradeTestCatalog.Item(OFFER_TWO_WAREHOUSES_SLOW, 8405L, 9405L, "Floor Fan", "40.00", "White"));
        insertStock(OFFER_TWO_WAREHOUSES_SLOW, 1L, 100);
        insertStock(OFFER_TWO_WAREHOUSES_SLOW, 2L, 100);
        fulfillment.extraDaysByWarehouse.put(2L, 4);
        try {
            JsonNode page = buyNow(caAddressId, OFFER_TWO_WAREHOUSES_SLOW);
            String sid = page.get("sid").asString();
            setAvailable(OFFER_TWO_WAREHOUSES_SLOW, 1L, 0);

            HttpResponse<String> changed = buyer.post(
                    "/api/buyer/v1/checkout/sessions/" + sid + "/submit",
                    submitBody(page.get("version").asLong(), submitToken(page), payOf(page), "tok_success"));
            assertThat(changed.statusCode()).as(changed.body()).isEqualTo(409);
            JsonNode err = body(changed);
            assertThat(err.get("code").asString()).isEqualTo("TRADE_PRICE_CHANGED");
            assertThat(err.get("details").get("reasons").toString()).contains("GROUP_CHANGED");
            JsonNode latest = err.get("details").get("latest");
            assertThat(latest.get("messages").toString()).contains("Your items have been regrouped for shipping.");

            HttpResponse<String> ok = buyer.post(
                    "/api/buyer/v1/checkout/sessions/" + sid + "/submit",
                    submitBody(latest.get("version").asLong(), submitToken(latest), payOf(latest), "tok_success"));
            assertThat(ok.statusCode()).as(ok.body()).isEqualTo(200);
            String parent = body(ok).get("parentOrderNo").asString();
            assertThat(jdbc.sql("SELECT warehouse_id FROM trade_order WHERE parent_order_no = ?")
                            .param(parent)
                            .query(Long.class)
                            .single())
                    .isEqualTo(2L);
        } finally {
            fulfillment.extraDaysByWarehouse.clear();
        }
    }

    /**
     * 再次购买与收据（phase1-closeout A12，iteration-4 #335）：付款后订单详情出现 REBUY 与 DOWNLOAD_RECEIPT；收据按父单汇总、
     * 版本 1；再次购买把商品按当前价加入购物车（下架的返回标题）；REORDER 来源直接建结算会话；别人的订单 404。
     */
    @Test
    @Order(30)
    void rebuyReceiptAndReorderCheckout() throws Exception {
        JsonNode page = buyNow(caAddressId, OFFER_TWO_WAREHOUSES);
        HttpResponse<String> ok = buyer.post(
                "/api/buyer/v1/checkout/sessions/" + page.get("sid").asString() + "/submit",
                submitBody(page.get("version").asLong(), submitToken(page), payOf(page), "tok_success"));
        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(200);
        String parent = body(ok).get("parentOrderNo").asString();
        String orderNo = body(ok).get("orderNos").get(0).asString();
        publishPaid(parent, total(parent));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(body(buyer.get("/api/buyer/v1/orders/" + orderNo))
                                .get("status")
                                .asString())
                        .isEqualTo("WAIT_SHIP"));
        JsonNode detail = body(buyer.get("/api/buyer/v1/orders/" + orderNo));
        assertThat(detail.get("actions").toString()).contains("REBUY").contains("DOWNLOAD_RECEIPT");

        HttpResponse<String> receipt = buyer.get("/api/buyer/v1/orders/parents/" + parent + "/receipt");
        assertThat(receipt.statusCode()).as(receipt.body()).isEqualTo(200);
        JsonNode r = body(receipt);
        assertThat(r.get("receiptNo").asString()).isEqualTo("R" + parent);
        assertThat(r.get("revision").asInt()).isEqualTo(1);
        assertThat(r.get("orders").size()).isEqualTo(1);
        assertThat(new BigDecimal(r.get("totals").get("payAmount").get("amount").asString()))
                .isEqualByComparingTo(new BigDecimal(payOf(page)));
        assertThat(r.get("orders").get(0).get("lines").get(0).get("title").asString())
                .isEqualTo("Desk Fan");

        HttpResponse<String> rebuy = buyer.post("/api/buyer/v1/orders/" + orderNo + "/rebuy", "{}");
        assertThat(rebuy.statusCode()).as(rebuy.body()).isEqualTo(200);
        assertThat(body(rebuy).get("added").asInt()).isEqualTo(1);
        assertThat(lines(body(buyer.get("/api/buyer/v1/cart"))).stream()
                        .map(l -> l.get("data").get("offerId").asString()))
                .contains(String.valueOf(OFFER_TWO_WAREHOUSES));

        HttpResponse<String> reorder = buyer.post(
                "/api/buyer/v1/checkout/sessions",
                "{\"source\":\"REORDER\",\"reorderNo\":\"" + orderNo + "\",\"addressId\":\"" + caAddressId + "\"}");
        assertThat(reorder.statusCode()).as(reorder.body()).isEqualTo(200);
        assertThat(reorder.body()).contains("Desk Fan");

        assertThat(buyer.post("/api/buyer/v1/orders/S0000000000000000000/rebuy", "{}")
                        .statusCode())
                .isEqualTo(404);
    }

    /**
     * 管理后台订单内部备注与 CSV 导出（phase1-closeout A13，iteration-4 #336）：备注只追加、审计只记长度；导出与列表同筛选、
     * 买家掩码、邮编只留前 3 位、记审计 trade:order:export；空备注 400。
     */
    @Test
    @Order(31)
    void adminRemarksAndCsvExport() throws Exception {
        String orderNo = jdbc.sql("SELECT order_no FROM trade_order WHERE parent_order_no = ?")
                .param(paidParent)
                .query(String.class)
                .list()
                .getFirst();
        HttpResponse<String> added = admin.post(
                "/api/admin/v1/orders/" + orderNo + "/remarks", "{\"content\":\"Buyer called about gift wrap\"}");
        assertThat(added.statusCode()).as(added.body()).isEqualTo(200);
        assertThat(admin.post("/api/admin/v1/orders/" + orderNo + "/remarks", "{\"content\":\"  \"}")
                        .statusCode())
                .isEqualTo(400);
        JsonNode remarks = body(admin.get("/api/admin/v1/orders/" + orderNo + "/remarks"));
        assertThat(remarks.size()).isEqualTo(1);
        assertThat(remarks.get(0).get("content").asString()).isEqualTo("Buyer called about gift wrap");
        assertThat(jdbc.sql("SELECT detail FROM operation_log WHERE action = 'trade.order.remark' AND target_id = ?")
                        .param(orderNo)
                        .query(String.class)
                        .single())
                .doesNotContain("gift wrap");

        HttpResponse<String> csv = admin.get("/api/admin/v1/orders.csv?parentOrderNo=" + paidParent);
        assertThat(csv.statusCode()).as(csv.body()).isEqualTo(200);
        assertThat(csv.headers().firstValue("Content-Type").orElse("")).startsWith("text/csv");
        String[] rows = csv.body().split("\r\n");
        assertThat(rows[0]).startsWith("order_no,parent_order_no,status,buyer");
        assertThat(rows).hasSizeGreaterThan(1);
        assertThat(csv.body())
                .contains(orderNo)
                .contains(",TX,733,")
                .doesNotContainPattern("(?<![0-9])73301(?![0-9])")
                .doesNotContain("trade.buyer@example.test");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM operation_log WHERE action = 'trade:order:export'")
                        .query(Long.class)
                        .single())
                .isGreaterThanOrEqualTo(1L);
    }

    /**
     * 详情页预估到手价与按邮编预计送达（iteration-4 #332–#334），经真实 HTTP：游客结果缓存，PriceChanged（提交后）失效并经 Redis 广播；
     * 预计送达可配送给窗口、受限州给原因、邮编格式 400；有 Redis 时装配的是 Redis pub/sub 实现且广播能回到订阅者。
     */
    @Test
    @Order(33)
    void concurrentFirstRequestsAfterLoginMergeGuestCartOnce() throws Exception {
        // 登录后页面与页头同时请求购物车，都带着游客令牌：游客购物车只能并入一次（不能数量翻倍，变更 iteration-5 #695）
        Browser b = new Browser();
        HttpResponse<String> added =
                b.post("/api/buyer/v1/cart/items", "{\"offerId\":\"" + OFFER_A + "\",\"quantity\":\"3\"}");
        assertThat(added.statusCode()).as(added.body()).isEqualTo(200);
        String guestToken = b.cookie("SHOP_CART");
        assertThat(guestToken).isNotNull();
        String userId = login(b, "Merge.Race@Example.test");

        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        List<java.util.concurrent.CompletableFuture<HttpResponse<String>>> calls = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            String path = i % 2 == 0 ? "/api/buyer/v1/cart" : "/api/buyer/v1/cart/count";
            calls.add(java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                try {
                    start.await();
                    return b.get(path);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }));
        }
        start.countDown();
        for (var c : calls) {
            assertThat(c.get(30, java.util.concurrent.TimeUnit.SECONDS).statusCode())
                    .isEqualTo(200);
        }

        assertThat(jdbc.sql("SELECT quantity FROM cart_item WHERE user_id = ? AND offer_id = ?")
                        .param(Long.parseLong(userId))
                        .param(OFFER_A)
                        .query(java.math.BigDecimal.class)
                        .single())
                .isEqualByComparingTo("3");
        JsonNode cart = body(b.get("/api/buyer/v1/cart"));
        assertThat(line(cart, 0).get("data").get("quantity").asString()).isEqualTo("3");
    }

    @Test
    @Order(32)
    void productPageEstimatesAndCacheInvalidation() throws Exception {
        assertThat(cacheInvalidation).isInstanceOf(com.yuanyuan.common.cache.RedisCacheInvalidation.class);
        List<String> received = new CopyOnWriteArrayList<>();
        cacheInvalidation.subscribe("test.roundtrip", received::add);
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            cacheInvalidation.broadcast("test.roundtrip", "ping");
            assertThat(received).contains("ping");
        });

        Browser guest = new Browser();
        catalog.put(new TradeTestCatalog.Item(OFFER_A, 8001L, 9001L, "Air Purifier", "129.00", "White"));
        JsonNode first = body(guest.get("/api/buyer/v1/offers/" + OFFER_A + "/price-estimate"));
        assertThat(first.get("effectivePrice").get("amount").asString()).isEqualTo("129.00");
        // 购买区小计（变更 iteration-5 #691）：按数量经 CART 计价，前端不做金额运算；数量非法 400
        JsonNode subtotal = body(guest.get("/api/buyer/v1/offers/" + OFFER_A + "/subtotal-estimate?quantity=3"));
        assertThat(subtotal.get("quantity").asInt()).isEqualTo(3);
        assertThat(subtotal.get("itemAmount").get("amount").asString()).isEqualTo("387.00");
        assertThat(subtotal.get("estimatedSubtotal").get("amount").asString()).isEqualTo("387.00");
        assertThat(guest.get("/api/buyer/v1/offers/" + OFFER_A + "/subtotal-estimate?quantity=0")
                        .statusCode())
                .isEqualTo(400);
        catalog.put(new TradeTestCatalog.Item(OFFER_A, 8001L, 9001L, "Air Purifier", "119.00", "White"));
        // 未发事件前仍是缓存（60 秒）
        assertThat(body(guest.get("/api/buyer/v1/offers/" + OFFER_A + "/price-estimate"))
                        .get("effectivePrice")
                        .get("amount")
                        .asString())
                .isEqualTo("129.00");
        tx.executeWithoutResult(st -> publisher.publishEvent(new com.yuanyuan.events.product.PriceChanged(
                UUID.randomUUID().toString(),
                String.valueOf(OFFER_A),
                Instant.now(),
                OFFER_A,
                8001L,
                1L,
                "REGULAR",
                Money.usd("129.00"),
                Money.usd("119.00"),
                2,
                Instant.now(),
                null)));
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(body(guest.get("/api/buyer/v1/offers/" + OFFER_A + "/price-estimate"))
                                .get("effectivePrice")
                                .get("amount")
                                .asString())
                        .isEqualTo("119.00"));
        catalog.put(new TradeTestCatalog.Item(OFFER_A, 8001L, 9001L, "Air Purifier", "129.00", "White"));

        JsonNode eta = body(guest.get("/api/buyer/v1/offers/" + OFFER_A + "/delivery-estimate?zip=94105"));
        assertThat(eta.get("shippable").asBoolean()).isTrue();
        assertThat(eta.get("deliverable").asBoolean()).as(eta.toString()).isTrue();
        assertThat(eta.get("earliest").asString()).isNotBlank();
        fulfillment.blockedStates.add("CA");
        try {
            JsonNode blocked = body(guest.get("/api/buyer/v1/offers/" + OFFER_A + "/delivery-estimate?zip=94105"));
            assertThat(blocked.get("deliverable").asBoolean()).isFalse();
            assertThat(blocked.get("reason").asString()).contains("CA");
        } finally {
            fulfillment.blockedStates.clear();
        }
        assertThat(guest.get("/api/buyer/v1/offers/" + OFFER_A + "/delivery-estimate?zip=941")
                        .statusCode())
                .isEqualTo(400);
    }

    void insertStock(long offer, long warehouse, int available) {
        jdbc.sql(
                        "INSERT INTO stock (id, seller_id, offer_id, product_id, warehouse_id, available, locked, committed, defective, safety_stock,"
                                + " in_stock, version, created_at, updated_at) VALUES (?, 1, ?, ?, ?, ?, 0, 0, 0, 0, 1, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .params(offer * 10 + warehouse + 1_000_000, offer, offer + 1000, warehouse, available)
                .update();
    }

    void setAvailable(long offer, long warehouse, int available) {
        jdbc.sql("UPDATE stock SET available = ?, version = version + 1 WHERE offer_id = ? AND warehouse_id = ?")
                .params(available, offer, warehouse)
                .update();
    }

    /** 每张子单的金额与它落库的金额明细之和一致，父单合计与子单之和一致（报表一致性巡检的口径）。 */
    void assertAmountsConsistent(String parent) {
        List<Map<String, Object>> orders = jdbc.sql(
                        "SELECT order_no, item_amount, discount_amount, pay_amount FROM trade_order WHERE parent_order_no = ?")
                .param(parent)
                .query()
                .listOfRows();
        BigDecimal item = BigDecimal.ZERO;
        BigDecimal pay = BigDecimal.ZERO;
        for (Map<String, Object> o : orders) {
            String orderNo = (String) o.get("order_no");
            BigDecimal detailPay = jdbc.sql(
                            "SELECT COALESCE(SUM(amount), 0) FROM order_amount_detail WHERE order_no = ?")
                    .param(orderNo)
                    .query(BigDecimal.class)
                    .single();
            BigDecimal detailItem = jdbc.sql(
                            "SELECT COALESCE(SUM(amount), 0) FROM order_amount_detail WHERE order_no = ? AND type = 'ITEM_PRICE'")
                    .param(orderNo)
                    .query(BigDecimal.class)
                    .single();
            BigDecimal detailDiscount = jdbc.sql(
                            "SELECT COALESCE(-SUM(amount), 0) FROM order_amount_detail WHERE order_no = ?"
                                    + " AND type IN ('ORDER_PROMO', 'COUPON', 'GIFT_PROMO', 'ITEM_PROMO')")
                    .param(orderNo)
                    .query(BigDecimal.class)
                    .single();
            assertThat((BigDecimal) o.get("pay_amount")).as(orderNo).isEqualByComparingTo(detailPay);
            assertThat((BigDecimal) o.get("item_amount")).as(orderNo).isEqualByComparingTo(detailItem);
            assertThat((BigDecimal) o.get("discount_amount")).as(orderNo).isEqualByComparingTo(detailDiscount);
            item = item.add((BigDecimal) o.get("item_amount"));
            pay = pay.add((BigDecimal) o.get("pay_amount"));
        }
        Map<String, Object> p = jdbc.sql(
                        "SELECT total_item_amount, total_pay_amount FROM parent_order WHERE parent_order_no = ?")
                .param(parent)
                .query()
                .singleRow();
        assertThat((BigDecimal) p.get("total_item_amount")).isEqualByComparingTo(item);
        assertThat((BigDecimal) p.get("total_pay_amount")).isEqualByComparingTo(pay);
    }

    Map<String, Object> recalcRow(String orderNo) {
        return jdbc.sql("SELECT * FROM order_tax_recalc WHERE order_no = ?")
                .param(orderNo)
                .query()
                .singleRow();
    }

    // ---------------------------------------------------------------- 工具

    void publishPaid(String parent, BigDecimal amount) {
        tx.executeWithoutResult(s -> publisher.publishEvent(new PaySucceeded(
                UUID.randomUUID().toString(),
                parent,
                Instant.now(),
                "PAY" + parent,
                parent,
                "NORMAL",
                "BUYER",
                "TXN-" + parent,
                Money.usd(amount),
                "STRIPE",
                "CARD",
                "ch_" + parent,
                "visa",
                "4242",
                null,
                Instant.now(),
                "self.vsmall.2c")));
    }

    BigDecimal total(String parent) {
        return jdbc.sql("SELECT total_pay_amount FROM parent_order WHERE parent_order_no = ?")
                .param(parent)
                .query(BigDecimal.class)
                .single();
    }

    /** 价内含税拆分落库（中国站 cn-#37）：计价结果里的行与运费价内税额、税率写入 order_item 与 trade_order；价外税下单这些列为空。 */
    @Test
    @Order(34)
    void inclusiveTaxSplitIsStoredOnOrderRows() throws Exception {
        tax.inclusiveRate = new BigDecimal("0.13");
        String parent;
        try {
            JsonNode page = buyNow(caAddressId, OFFER_B);
            JsonNode r = body(buyer.post(
                    "/api/buyer/v1/checkout/sessions/" + page.get("sid").asString() + "/submit",
                    submitBody(page.get("version").asLong(), submitToken(page), payOf(page), "tok_success")));
            parent = r.get("parentOrderNo").asString();
        } finally {
            tax.inclusiveRate = null;
        }
        Map<String, Object> item = jdbc.sql(
                        "SELECT i.item_amount - i.discount_amount AS net, i.included_tax_amount, i.tax_rate FROM order_item i"
                                + " JOIN trade_order o ON o.order_no = i.order_no WHERE o.parent_order_no = ?")
                .param(parent)
                .query()
                .singleRow();
        BigDecimal net = (BigDecimal) item.get("net");
        assertThat((BigDecimal) item.get("tax_rate")).isEqualByComparingTo("0.13");
        assertThat((BigDecimal) item.get("included_tax_amount"))
                .isEqualByComparingTo(net.multiply(new BigDecimal("0.13"))
                        .divide(new BigDecimal("1.13"), 2, java.math.RoundingMode.HALF_UP));
        Map<String, Object> order = jdbc.sql(
                        "SELECT freight_amount - shipping_discount_amount AS freight, included_freight_tax, freight_tax_rate"
                                + " FROM trade_order WHERE parent_order_no = ?")
                .param(parent)
                .query()
                .singleRow();
        assertThat((BigDecimal) order.get("freight_tax_rate")).isEqualByComparingTo("0.13");
        assertThat((BigDecimal) order.get("included_freight_tax"))
                .isEqualByComparingTo(((BigDecimal) order.get("freight"))
                        .max(BigDecimal.ZERO)
                        .multiply(new BigDecimal("0.13"))
                        .divide(new BigDecimal("1.13"), 2, java.math.RoundingMode.HALF_UP));
        // 价外税（此前的下单）不写这些列
        assertThat(jdbc.sql("SELECT COUNT(*) FROM order_item WHERE included_tax_amount IS NOT NULL AND order_no NOT IN"
                                + " (SELECT order_no FROM trade_order WHERE parent_order_no = ?)")
                        .param(parent)
                        .query(Long.class)
                        .single())
                .isZero();
    }

    JsonNode buyNow(String address, long... offers) throws Exception {
        List<String> lines = new ArrayList<>();
        for (long o : offers) {
            lines.add("{\"offerId\":\"" + o + "\",\"quantity\":\"1\"}");
        }
        HttpResponse<String> r = buyer.post(
                "/api/buyer/v1/checkout/sessions",
                "{\"source\":\"BUY_NOW\",\"buyNowLines\":[" + String.join(",", lines) + "],\"addressId\":\"" + address
                        + "\"}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        return body(r);
    }

    static String submitBody(long version, String token, String pay, String confirmation) {
        return "{\"expectVersion\":" + version + ",\"submitToken\":\"" + token
                + "\",\"expectedPayAmount\":{\"amount\":\"" + pay
                + "\",\"currency\":\"USD\"},\"paymentMethod\":{\"methodType\":\"CARD\",\"confirmationRef\":\""
                + confirmation + "\"}}";
    }

    static String submitToken(JsonNode page) {
        return page.get("components")
                .get("submitBar")
                .get("data")
                .get("submitToken")
                .asString();
    }

    static String payOf(JsonNode page) {
        return page.get("components")
                .get("summary")
                .get("data")
                .get("payAmount")
                .get("amount")
                .asString();
    }

    static String groupKey(JsonNode page) {
        for (JsonNode id : page.get("hierarchy").get("children").get("page")) {
            if (id.asString().startsWith("group:")) {
                return id.asString().substring("group:".length());
            }
        }
        throw new AssertionError("no group");
    }

    static JsonNode component(JsonNode page, String id) {
        JsonNode c = page.get("components").get(id);
        assertThat(c).as("component " + id + " in " + page).isNotNull();
        return c;
    }

    static List<JsonNode> lines(JsonNode page) {
        List<JsonNode> out = new ArrayList<>();
        page.get("components").forEach(c -> {
            if ("line".equals(c.get("type").asString())) {
                out.add(c);
            }
        });
        return out;
    }

    static JsonNode line(JsonNode page, int i) {
        return lines(page).get(i);
    }

    static String lineKeyOf(JsonNode page, long offerId) {
        return lines(page).stream()
                .filter(l -> l.get("data").get("offerId").asString().equals(String.valueOf(offerId)))
                .findFirst()
                .orElseThrow()
                .get("data")
                .get("lineKey")
                .asString();
    }

    String createAddress(Browser b, String state, String zip, String city) throws Exception {
        HttpResponse<String> r = b.post(
                "/api/buyer/v1/addresses",
                "{\"address\":{\"receiverName\":\"Ann Buyer\",\"phone\":\"+15125550100\","
                        + "\"country\":\"US\",\"region\":\"" + state + "\",\"city\":\"" + city
                        + "\",\"line1\":\"1 Main St\",\"postalCode\":\"" + zip
                        + "\"},\"verified\":false}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(201);
        return body(r).get("id").asString();
    }

    String login(Browser b, String email) throws Exception {
        HttpResponse<String> sent = b.post("/api/buyer/v1/auth/otp/send", "{\"email\":\"" + email + "\"}");
        assertThat(sent.statusCode()).as(sent.body()).isEqualTo(200);
        String challengeId = body(sent).get("challengeId").asString();
        String code = AccountFlowIntegrationTest.match(
                mail.last(email.toLowerCase(), "verification code").subject(), "(\\d{6})");
        HttpResponse<String> verified = b.post(
                "/api/buyer/v1/auth/otp/verify",
                "{\"challengeId\":\"" + challengeId + "\",\"email\":\"" + email + "\",\"code\":\"" + code + "\"}");
        assertThat(verified.statusCode()).as(verified.body()).isEqualTo(200);
        return body(verified).get("userId").asString();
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
            return http.send(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> post(String path, String body) throws Exception {
            return send("POST", path, body, true);
        }

        HttpResponse<String> send(String method, String path, String body, boolean withCsrf) throws Exception {
            if (cookie("XSRF-TOKEN") == null) {
                get("/api/buyer/v1/auth/providers");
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
            return URI.create(path.startsWith("http") ? path : "http://localhost:" + port + path);
        }
    }
}
