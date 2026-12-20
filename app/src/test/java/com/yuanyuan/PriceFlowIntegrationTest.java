package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.testing.MutableClock;
import com.yuanyuan.events.product.PriceApprovalRequested;
import com.yuanyuan.events.product.PriceChanged;
import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.product.api.ChangeRequestStatus;
import com.yuanyuan.product.api.ChangeSource;
import com.yuanyuan.product.api.PriceAdminApi;
import com.yuanyuan.product.api.PriceQueryApi;
import com.yuanyuan.product.api.PriceSellerApi;
import com.yuanyuan.product.api.PriceType;
import com.yuanyuan.product.application.price.PriceScheduleService;
import com.yuanyuan.product.application.price.PriceSnapshotService;
import com.yuanyuan.product.application.price.PricedOfferLookup;
import com.yuanyuan.product.application.price.PricedOfferLookup.PricedOffer;
import java.math.BigDecimal;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 价格切片端到端（真实 HTTP + 员工会话，MySQL + Redis 容器）：设价 → 有效价 → 护栏二次确认 / 审批 → 限时价窗口（读时判定与到点任务）
 * → MSRP 核验与划线价 → 改价日志与审计 → PriceChanged 发布 → 每日快照与参考价。
 * 先走完所有 HTTP 步骤，再拨动时钟直接调用服务（拨钟会让员工会话超时）。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
class PriceFlowIntegrationTest {

    static final long OFFER = 101;
    static final long DRAFT_OFFER = 102;
    static final long BANNED_OFFER = 103;
    static final long OTHER_SELLER_OFFER = 104;
    static final long PRODUCT = 9001;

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

        /** 从真实时间开始（员工 TOTP 按时钟校验），之后由测试拨动。 */
        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock(Instant.now());
        }

        @Bean
        EventCapture eventCapture() {
            return new EventCapture();
        }

        /** 可控的 offer 摘要：优先于 offer 子域的真实实现（本测试自带，不依赖 PendingSliceStubsPrice）。 */
        @Bean
        @Primary
        TestOffers testOffers() {
            return new TestOffers();
        }

        /** 可控的有货状态：优先于库存模块的真实实现。 */
        @Bean
        @Primary
        TestStock testStock() {
            return new TestStock();
        }
    }

    static class TestOffers implements PricedOfferLookup {
        private final Map<Long, PricedOffer> offers = new ConcurrentHashMap<>();

        void put(PricedOffer offer) {
            offers.put(offer.offerId(), offer);
        }

        @Override
        public Map<Long, PricedOffer> find(Collection<Long> offerIds) {
            Map<Long, PricedOffer> out = new LinkedHashMap<>();
            offerIds.stream().filter(offers::containsKey).forEach(id -> out.put(id, offers.get(id)));
            return out;
        }

        @Override
        public Map<Long, PricedOffer> findByProducts(Collection<Long> productIds) {
            Map<Long, PricedOffer> out = new LinkedHashMap<>();
            offers.values().stream()
                    .filter(o -> o.productId() != null && productIds.contains(o.productId()))
                    .forEach(o -> out.put(o.offerId(), o));
            return out;
        }
    }

    static class TestStock implements StockQueryApi {
        private final Map<Long, Boolean> inStock = new ConcurrentHashMap<>();

        void put(long offerId, boolean available) {
            inStock.put(offerId, available);
        }

        @Override
        public List<OfferStockView> batchGetStock(List<Long> offerIds) {
            return offerIds.stream()
                    .filter(inStock::containsKey)
                    .map(id -> new OfferStockView(id, 0, BigDecimal.ONE, BigDecimal.ZERO, inStock.get(id), List.of()))
                    .toList();
        }
    }

    /** 同步记录发布的价格事件（业务事务内发布）。 */
    static class EventCapture {
        final List<PriceChanged> changed = new CopyOnWriteArrayList<>();
        final List<PriceApprovalRequested> approvals = new CopyOnWriteArrayList<>();

        @RecordedAfterCommit
        public void on(PriceChanged e) {
            changed.add(e);
        }

        @RecordedAfterCommit
        public void on(PriceApprovalRequested e) {
            approvals.add(e);
        }

        PriceChanged last() {
            return changed.getLast();
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    MutableClock clock;

    @Autowired
    EventCapture events;

    @Autowired
    TestOffers offers;

    @Autowired
    TestStock stock;

    @Autowired
    PriceQueryApi query;

    @Autowired
    PriceSellerApi seller;

    @Autowired
    PriceAdminApi admin;

    @Autowired
    PriceScheduleService schedule;

    @Autowired
    PriceSnapshotService snapshot;

    final JsonMapper json = JsonMapper.builder().build();

    class Browser {
        final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();

        HttpResponse<String> get(String path) throws Exception {
            return http.send(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> post(String path, String body) throws Exception {
            return send("POST", path, body);
        }

        HttpResponse<String> send(String method, String path, String body) throws Exception {
            if (xsrf() == null) {
                get("/api/buyer/v1/auth/providers");
            }
            HttpRequest.Builder b = HttpRequest.newBuilder(uri(path))
                    .header("Content-Type", "application/json")
                    .header("X-XSRF-TOKEN", xsrf())
                    .method(
                            method,
                            body == null
                                    ? HttpRequest.BodyPublishers.noBody()
                                    : HttpRequest.BodyPublishers.ofString(body));
            return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        }

        String xsrf() {
            return cookies.getCookieStore().getCookies().stream()
                    .filter(c -> c.getName().equals("XSRF-TOKEN"))
                    .map(java.net.HttpCookie::getValue)
                    .findFirst()
                    .orElse(null);
        }

        URI uri(String path) {
            return URI.create("http://localhost:" + port + path);
        }
    }

    JsonNode body(HttpResponse<String> r) {
        return json.readTree(r.body());
    }

    Browser loginAdmin() throws Exception {
        Browser admin = new Browser();
        JsonNode first = body(admin.post(
                "/api/admin/v1/auth/login",
                "{\"email\":\"admin@example.test\",\"password\":\"Test-Admin-Password-1\"}"));
        HttpResponse<String> enrolled = admin.post(
                "/api/admin/v1/auth/mfa/enroll",
                "{\"enrollToken\":\"" + first.get("enrollToken").asString() + "\",\"totp\":\""
                        + AccountFlowIntegrationTest.totp(
                                first.get("totpSecret").asString(), 0) + "\"}");
        assertThat(enrolled.statusCode()).as(enrolled.body()).isEqualTo(200);
        return admin;
    }

    Browser loginOps(Browser admin) throws Exception {
        HttpResponse<String> created = admin.post(
                "/api/admin/v1/system/accounts",
                "{\"loginEmail\":\"pricing.ops@example.test\",\"name\":\"Ops\",\"roleIds\":[\"2\"]}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        Browser ops = new Browser();
        JsonNode first = body(ops.post(
                "/api/admin/v1/auth/login",
                "{\"email\":\"pricing.ops@example.test\",\"password\":\""
                        + body(created).get("initialPassword").asString() + "\"}"));
        HttpResponse<String> enrolled = ops.post(
                "/api/admin/v1/auth/mfa/enroll",
                "{\"enrollToken\":\"" + first.get("enrollToken").asString() + "\",\"totp\":\""
                        + AccountFlowIntegrationTest.totp(
                                first.get("totpSecret").asString(), 0) + "\"}");
        assertThat(enrolled.statusCode()).as(enrolled.body()).isEqualTo(200);
        // 新建员工首次登录须先改密，改密前业务接口一律 403（变更 iteration-5 #1027）
        HttpResponse<String> changed = ops.post(
                "/api/admin/v1/auth/password",
                "{\"currentPassword\":\"" + body(created).get("initialPassword").asString()
                        + "\",\"newPassword\":\"Staff-" + java.util.UUID.randomUUID() + "\"}");
        assertThat(changed.statusCode()).as(changed.body()).isEqualTo(204);
        return ops;
    }

    static String change(String requestId, long offerId, String type, String amount) {
        return "{\"requestId\":\"" + requestId + "\",\"reason\":\"test\",\"items\":[{\"offerId\":\"" + offerId
                + "\",\"type\":\"" + type + "\",\"amount\":{\"amount\":\"" + amount + "\",\"currency\":\"USD\"}}]}";
    }

    static String rid() {
        return UUID.randomUUID().toString();
    }

    JsonNode effective(Browser b) throws Exception {
        HttpResponse<String> r = b.get("/api/admin/v1/prices/offers/" + OFFER);
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        return body(r);
    }

    @Test
    void priceLifecycle() throws Exception {
        // 毫秒精度（DATETIME(3)），从真实时间开始（员工 TOTP 按时钟校验）
        clock.set(Instant.now().truncatedTo(ChronoUnit.MILLIS));
        offers.put(new PricedOffer(OFFER, PRODUCT, 1, "ON_SHELF", false, null));
        offers.put(new PricedOffer(DRAFT_OFFER, null, 1, "DRAFT", false, null));
        offers.put(new PricedOffer(BANNED_OFFER, PRODUCT, 1, "BANNED", false, null));
        offers.put(new PricedOffer(OTHER_SELLER_OFFER, PRODUCT, 2, "ON_SHELF", false, null));
        stock.put(OFFER, true);
        Browser adminUi = loginAdmin();

        // 没有价格：没有有效价，上架前置条件不满足
        assertThat(effective(adminUi).get("effective").isNull()).isTrue();
        assertThat(query.hasEffectivePrice(List.of(OFFER), null)).containsEntry(OFFER, false);

        // A. 首次设价立即生效
        String first = rid();
        HttpResponse<String> applied =
                adminUi.post("/api/admin/v1/prices/changes", change(first, OFFER, "REGULAR", "199.90"));
        assertThat(applied.statusCode()).as(applied.body()).isEqualTo(200);
        assertThat(body(applied).get("items").get(0).get("status").asString()).isEqualTo("APPLIED");
        JsonNode e1 = effective(adminUi);
        assertThat(e1.get("effective").get("unitPrice").get("amount").asString())
                .isEqualTo("199.90");
        assertThat(e1.get("effective").get("source").asString()).isEqualTo("LIST");
        assertThat(e1.get("effective").get("strikeType").asString()).isEqualTo("NONE");
        assertThat(e1.get("priceVersion").asString()).isEqualTo("1");
        assertThat(events.last().priceType()).isEqualTo("LIST");
        assertThat(events.last().oldAmount()).isNull();
        assertThat(events.last().newAmount()).isEqualTo(Money.usd("199.90"));
        assertThat(query.hasEffectivePrice(List.of(OFFER, DRAFT_OFFER), null))
                .containsEntry(OFFER, true)
                .containsEntry(DRAFT_OFFER, false);

        // 幂等：同一 requestId 重放返回首次结果，不再写入
        HttpResponse<String> replay =
                adminUi.post("/api/admin/v1/prices/changes", change(first, OFFER, "REGULAR", "1.00"));
        assertThat(body(replay).get("items").get(0).get("changeRequestId").asString())
                .isEqualTo(
                        body(applied).get("items").get(0).get("changeRequestId").asString());
        assertThat(effective(adminUi).get("priceVersion").asString()).isEqualTo("1");

        // B. 只能给已绑定产品、未禁售、属于自营的 offer 设价；金额不静默舍入
        HttpResponse<String> draft =
                adminUi.post("/api/admin/v1/prices/changes", change(rid(), DRAFT_OFFER, "REGULAR", "10.00"));
        assertThat(draft.statusCode()).isEqualTo(422);
        assertThat(body(draft).get("code").asString()).isEqualTo("PRICE_OFFER_NOT_PRICEABLE");
        assertThat(adminUi.post("/api/admin/v1/prices/changes", change(rid(), BANNED_OFFER, "REGULAR", "10.00"))
                        .statusCode())
                .isEqualTo(422);
        assertThat(adminUi.post("/api/admin/v1/prices/changes", change(rid(), OTHER_SELLER_OFFER, "REGULAR", "10.00"))
                        .statusCode())
                .isEqualTo(404);
        HttpResponse<String> badAmount =
                adminUi.post("/api/admin/v1/prices/changes", change(rid(), OFFER, "REGULAR", "19.999"));
        assertThat(badAmount.statusCode()).isEqualTo(400);
        assertThat(body(badAmount).get("code").asString()).isEqualTo("PRICE_INVALID_AMOUNT");

        tick();
        // C. “$199.9 打成 $19.99”：全局护栏降幅 30% → 二次确认；确认前不生效
        HttpResponse<String> preview =
                adminUi.post("/api/admin/v1/prices/changes/preview", change(rid(), OFFER, "REGULAR", "19.99"));
        assertThat(body(preview).get("avgChangePct").asString()).isEqualTo("-90.00");
        assertThat(body(preview).get("flagged").get(0).get("hits").get(0).asString())
                .isEqualTo("DROP_OVER_LIMIT");
        String typo = rid();
        JsonNode needConfirm =
                body(adminUi.post("/api/admin/v1/prices/changes", change(typo, OFFER, "REGULAR", "19.99")));
        assertThat(needConfirm.get("items").get(0).get("status").asString()).isEqualTo("NEED_CONFIRM");
        assertThat(effective(adminUi)
                        .get("effective")
                        .get("unitPrice")
                        .get("amount")
                        .asString())
                .isEqualTo("199.90");
        tick();
        JsonNode confirmed = body(adminUi.post("/api/admin/v1/prices/changes/" + typo + "/confirm", null));
        assertThat(confirmed.get("items").get(0).get("status").asString()).isEqualTo("APPLIED");
        assertThat(effective(adminUi)
                        .get("effective")
                        .get("unitPrice")
                        .get("amount")
                        .asString())
                .isEqualTo("19.99");

        tick();
        // D. 涨价（全局护栏无涨幅限制）立即生效
        adminUi.post("/api/admin/v1/prices/changes", change(rid(), OFFER, "REGULAR", "100.00"));
        assertThat(effective(adminUi).get("priceVersion").asString()).isEqualTo("3");

        tick();
        // E. 限时价排期同样经过护栏：降 50% → 须确认，改价单保留
        Instant saleStart = clock.instant().plus(Duration.ofHours(1));
        Instant saleEnd = saleStart.plus(Duration.ofHours(24));
        String saleRid = rid();
        HttpResponse<String> sale = adminUi.post(
                "/api/admin/v1/prices/sales",
                "{\"requestId\":\"" + saleRid + "\",\"offerId\":\"" + OFFER
                        + "\",\"amount\":{\"amount\":\"50.00\",\"currency\":\"USD\"},\"startAt\":\"" + saleStart
                        + "\",\"endAt\":\"" + saleEnd + "\"}");
        assertThat(sale.statusCode()).as(sale.body()).isEqualTo(422);
        assertThat(body(sale).get("code").asString()).isEqualTo("PRICE_GUARDRAIL_CONFIRM_REQUIRED");
        assertThat(body(sale).get("details").get("requestId").asString()).isEqualTo(saleRid);
        assertThat(body(adminUi.post("/api/admin/v1/prices/changes/" + saleRid + "/confirm", null))
                        .get("items")
                        .get(0)
                        .get("status")
                        .asString())
                .isEqualTo("APPLIED");
        // 未来开始的限时价不立即发事件、不增加价格版本
        assertThat(effective(adminUi).get("priceVersion").asString()).isEqualTo("3");
        // 与已排期窗口重叠即拒绝
        HttpResponse<String> overlap = adminUi.post(
                "/api/admin/v1/prices/changes",
                "{\"requestId\":\"" + rid() + "\",\"items\":[{\"offerId\":\"" + OFFER
                        + "\",\"type\":\"SALE\",\"amount\":{\"amount\":\"90.00\"},\"startAt\":\""
                        + saleStart.plus(Duration.ofHours(2)) + "\",\"endAt\":\""
                        + saleEnd.plus(Duration.ofHours(2)) + "\"}]}");
        assertThat(body(overlap).get("code").asString()).isEqualTo("PRICE_SALE_OVERLAP");

        // F. offer 级护栏要求审批：涨幅超 10% → 待审批；不能审批自己的改价；另一员工审批后生效
        HttpResponse<String> rail = adminUi.send(
                "PUT",
                "/api/admin/v1/prices/guardrails",
                "{\"scope\":\"OFFER\",\"scopeId\":\"" + OFFER + "\",\"maxRisePct\":10,\"requireApproval\":true}");
        assertThat(rail.statusCode()).as(rail.body()).isEqualTo(204);
        assertThat(body(adminUi.get("/api/admin/v1/prices/guardrails")).size()).isEqualTo(2);
        tick();
        JsonNode pending =
                body(adminUi.post("/api/admin/v1/prices/changes", change(rid(), OFFER, "REGULAR", "120.00")));
        assertThat(pending.get("items").get(0).get("status").asString()).isEqualTo("PENDING_APPROVAL");
        assertThat(events.approvals).hasSize(1);
        assertThat(events.approvals.getFirst().hits()).containsExactly("RISE_OVER_LIMIT");
        String requestRef = pending.get("items").get(0).get("changeRequestId").asString();
        HttpResponse<String> self = adminUi.post("/api/admin/v1/prices/approvals/" + requestRef, "{\"approve\":true}");
        assertThat(self.statusCode()).isEqualTo(403);
        assertThat(body(self).get("code").asString()).isEqualTo("PRICE_SELF_APPROVAL");
        Browser ops = loginOps(adminUi);
        tick();
        JsonNode queue = body(ops.get("/api/admin/v1/prices/approvals"));
        assertThat(queue.get("total").asLong()).isEqualTo(1);
        assertThat(queue.get("items").get(0).get("currentAmount").get("amount").asString())
                .isEqualTo("100.00");
        assertThat(ops.post("/api/admin/v1/prices/approvals/" + requestRef, "{\"approve\":true}")
                        .statusCode())
                .isEqualTo(204);
        assertThat(effective(adminUi)
                        .get("effective")
                        .get("unitPrice")
                        .get("amount")
                        .asString())
                .isEqualTo("120.00");
        assertThat(body(ops.get("/api/admin/v1/prices/approvals")).get("total").asLong())
                .isZero();

        // G. MSRP：提交（须附依据）→ 核验通过后作划线价
        HttpResponse<String> noEvidence = adminUi.post(
                "/api/admin/v1/prices/msrp", "{\"offerId\":\"" + OFFER + "\",\"amount\":{\"amount\":\"159.99\"}}");
        assertThat(body(noEvidence).get("code").asString()).isEqualTo("PRICE_EVIDENCE_REQUIRED");
        HttpResponse<String> msrp = adminUi.post(
                "/api/admin/v1/prices/msrp",
                "{\"offerId\":\"" + OFFER
                        + "\",\"amount\":{\"amount\":\"159.99\"},\"evidenceRef\":\"s3://evidence/msrp-101.pdf\"}");
        assertThat(msrp.statusCode()).as(msrp.body()).isEqualTo(201);
        assertThat(effective(adminUi).get("effective").get("strikeType").asString())
                .isEqualTo("NONE");
        String msrpId = body(msrp).get("priceId").asString();
        assertThat(ops.post("/api/admin/v1/prices/msrp/" + msrpId + "/verify", "{\"approve\":true}")
                        .statusCode())
                .isEqualTo(204);
        JsonNode withStrike = effective(adminUi).get("effective");
        assertThat(withStrike.get("strikeType").asString()).isEqualTo("MSRP");
        assertThat(withStrike.get("strikePrice").get("amount").asString()).isEqualTo("159.99");
        assertThat(events.last().priceType()).isEqualTo("MSRP");

        // H. 改价日志与审计
        JsonNode logs = body(adminUi.get("/api/admin/v1/prices/offers/" + OFFER + "/logs"));
        assertThat(logs.get("total").asLong()).isEqualTo(5);
        assertThat(logs.get("items").get(0).get("priceType").asString()).isEqualTo("MSRP");
        assertThat(logs.get("items").get(0).get("priceVersion").asString()).isEqualTo("5");
        // 重放同一 requestId 不重复记审计；失败的改价随事务回滚不记
        assertThat(body(adminUi.get("/api/admin/v1/system/audit-logs?action=product:price:change"))
                        .get("total")
                        .asLong())
                .isEqualTo(4);
        assertThat(body(adminUi.get("/api/admin/v1/system/audit-logs?action=product:price:approve"))
                        .get("total")
                        .asLong())
                .isEqualTo(1);
        assertThat(adminUi.get("/api/admin/v1/prices/offers/" + OFFER + "/strike-evidence")
                        .statusCode())
                .isEqualTo(200);

        // ---------- 以下拨动时钟，直接调用服务 ----------

        // I. 限时价窗口：开始时刻读时判定即生效（任务尚未运行）
        clock.set(saleStart);
        PriceQueryApi.EffectivePriceView onSale = effectiveNow();
        assertThat(onSale.unitPrice()).isEqualTo(Money.usd("50.00"));
        assertThat(onSale.source()).isEqualTo("SALE");
        assertThat(onSale.regularPrice()).isEqualTo(Money.usd("120.00"));
        assertThat(onSale.saleEndsAt()).isEqualTo(saleEnd);
        assertThat(onSale.strikeType()).isEqualTo("MSRP");
        // 到点任务：SCHEDULED → ACTIVE，记日志（版本 +1）并发 PriceChanged
        int before = events.changed.size();
        assertThat(schedule.runDue(clock.instant())).isEqualTo(1);
        assertThat(events.changed).hasSize(before + 1);
        PriceChanged started = events.last();
        assertThat(started.priceType()).isEqualTo("SALE");
        assertThat(started.oldAmount()).isEqualTo(Money.usd("120.00"));
        assertThat(started.newAmount()).isEqualTo(Money.usd("50.00"));
        assertThat(started.priceVersion()).isEqualTo(6);
        // 重复触发不重复处理
        assertThat(schedule.runDue(clock.instant())).isZero();

        // J. 结束时刻恢复标准价，任务发结束事件
        clock.set(saleEnd);
        assertThat(effectiveNow().source()).isEqualTo("LIST");
        assertThat(schedule.runDue(clock.instant())).isEqualTo(1);
        assertThat(events.last().oldAmount()).isEqualTo(Money.usd("50.00"));
        assertThat(events.last().newAmount()).isEqualTo(Money.usd("120.00"));
        assertThat(events.last().priceVersion()).isEqualTo(7);

        // K. 进行中的限时价可取消，立即恢复并发事件
        Instant now = clock.instant();
        PriceSellerApi.PriceChangeResult quick = seller.changePrices(
                1,
                new PriceSellerApi.ChangePriceCommand(
                        rid(),
                        ChangeSource.AGENT,
                        null,
                        List.of(new PriceSellerApi.PriceItem(
                                OFFER, PriceType.SALE, Money.usd("110.00"), now, now.plus(Duration.ofHours(2)))),
                        7L));
        assertThat(quick.items().getFirst().status()).isEqualTo(ChangeRequestStatus.APPLIED);
        assertThat(effectiveNow().unitPrice()).isEqualTo(Money.usd("110.00"));
        long saleId = jdbc.sql("SELECT price_id FROM price_change_request WHERE id = ?")
                .param(quick.items().getFirst().changeRequestId())
                .query(Long.class)
                .single();
        seller.cancelSale(1, saleId, 7L);
        assertThat(effectiveNow().unitPrice()).isEqualTo(Money.usd("120.00"));
        assertThat(events.last().newAmount()).isEqualTo(Money.usd("120.00"));
        assertThatThrownBy(() -> seller.cancelSale(1, saleId, 7L))
                .isInstanceOfSatisfying(
                        BizException.class, b -> assertThat(b.code()).isEqualTo("PRICE_STATE"));

        // L. 每日快照与参考价（洛杉矶业务日）
        LocalDate bizDate = PriceSnapshotService.lastClosedBizDate(clock.instant());
        assertThat(snapshot.run(bizDate, clock.instant())).isEqualTo(1);
        assertThat(jdbc.sql("SELECT on_shelf FROM price_daily WHERE offer_id = ? AND biz_date = ?")
                        .params(OFFER, bizDate)
                        .query(Boolean.class)
                        .single())
                .isTrue();
        assertThat(jdbc.sql("SELECT msrp FROM offer_reference_price WHERE offer_id = ?")
                        .param(OFFER)
                        .query(java.math.BigDecimal.class)
                        .single())
                .isEqualByComparingTo("159.99");
        // 重跑同一业务日覆盖，不重复
        snapshot.run(bizDate, clock.instant());
        assertThat(jdbc.sql("SELECT COUNT(*) FROM price_daily WHERE offer_id = ?")
                        .param(OFFER)
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);
        PriceAdminApi.StrikeEvidenceView evidence = admin.getStrikeEvidence(OFFER, null, null);
        assertThat(evidence.daily()).hasSize(1);
        assertThat(evidence.msrp())
                .extracting(PriceAdminApi.MsrpEvidenceView::verifyStatus)
                .contains("VERIFIED");

        // M. 按产品聚合起价（在售、非赠品）
        PriceQueryApi.ProductPriceSummaryView summary =
                query.getProductPriceSummaries(List.of(PRODUCT)).get(PRODUCT);
        assertThat(summary.minPrice()).isEqualTo(Money.usd("120.00"));
        assertThat(summary.lowestOfferId()).isEqualTo(OFFER);
        assertThat(summary.offerCount()).isEqualTo(1);
        assertThat(summary.minStrike()).isEqualTo(Money.usd("159.99"));

        // N. 日志按版本倒序，总数 = 版本数
        assertThat(seller.listChangeLog(1, OFFER, new PageQuery(1, 50)).total()).isEqualTo(9);
    }

    /** 每步间隔 1 秒，让改价行有先后（同一毫秒的计划调价会取消而不是截断前一行）。 */
    void tick() {
        clock.advance(Duration.ofSeconds(1));
    }

    PriceQueryApi.EffectivePriceView effectiveNow() {
        return query.getEffectivePrices(new PriceQueryApi.EffectivePriceQuery(
                        List.of(new PriceQueryApi.OfferQty(OFFER, Quantity.of(1))), null, null, null, true))
                .getFirst();
    }
}
