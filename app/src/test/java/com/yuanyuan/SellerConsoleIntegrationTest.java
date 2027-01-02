package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.events.fulfillment.ReturnShipmentSigned;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/** 商家后台整链走真实 HTTP（iteration-5 #1066）：铺品审核、改价改库存、上架、买家下单、商家发货、退货退款、货款明细，以及两个商家之间的隔离。 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SellerConsoleIntegrationTest extends SellerHttpTestBase {

    static final String WEBHOOK_SECRET = "whsec_test_local_only";

    @Autowired
    ApplicationEventPublisher publisher;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    ApplicationContext context;

    final String tag = UUID.randomUUID().toString().substring(0, 6);
    String sellerId;
    String ownerEmail;
    Browser owner;
    Browser other;
    Browser buyer;
    String category;
    String image;
    String offerId;
    String productId;
    String orderNo;
    String itemId;
    String aftersaleNo;

    @Test
    @Order(1)
    void newProductGoesThroughReviewAndOntoTheShelf() throws Exception {
        ownerEmail = email("console");
        sellerId = activeSeller("Console " + tag, ownerEmail);
        owner = login(ownerEmail);
        String otherEmail = email("other");
        activeSeller("Other " + tag, otherEmail);
        other = login(otherEmail);
        ok(admin.send(
                "POST",
                "/api/admin/v1/settlement/sellers/commission-rules",
                Map.of("scopeType", "SELLER", "scopeId", sellerId, "rate", "0.10")));
        String root = adminId("/api/admin/v1/catalog/categories", Map.of("name", "Home " + tag));
        category = adminId(
                "/api/admin/v1/catalog/categories",
                Map.of("parentId", root, "name", "Mugs " + tag, "taxCode", "txcd_99999999"));
        assertThat(ok(owner.get(SELLER + "/products/categories")).toString()).contains(category);

        image = upload(owner);
        // 没设发货地址不能建商品
        error(submit(owner, "MUG-1", image), 409, "MERCHANT_SHIPPING_REQUIRED");
        shipping(owner);
        shipping(other);
        error(submit(owner, "MUG-1", "https://evil.example/a.png"), 400, "MERCHANT_IMAGE_INVALID");

        JsonNode submitted = ok(submit(owner, "MUG-1", image));
        String submissionId = submitted.get("submissionId").asString();
        offerId = submitted.at("/offerIds/0").asString();
        // 审核前上不了架，会说明原因
        JsonNode early = ok(owner.send("POST", SELLER + "/offers/on-shelf", Map.of("offerIds", List.of(offerId))));
        assertThat(early.at("/failed/0/offerId").asString()).isEqualTo(offerId);
        assertThat(early.at("/failed/0/reason").asString()).isNotBlank();
        error(
                other.send("POST", SELLER + "/products/submissions/" + submissionId + "/withdraw", Map.of()),
                404,
                "PRODUCT_SUBMISSION_NOT_FOUND");

        ok(admin.send(
                "POST",
                "/api/admin/v1/product-reviews/submissions/" + submissionId + "/review",
                Map.of("approve", true)));
        JsonNode mine = ok(owner.get(SELLER + "/products/submissions")).at("/items/0");
        assertThat(mine.get("status").asString()).isEqualTo("APPROVED");
        productId = mine.get("productId").asString();
        // 商家写的描述按纯文本处理
        assertThat(jdbc.sql("SELECT content FROM product_detail WHERE product_id = ?")
                        .param(productId)
                        .query(String.class)
                        .single())
                .doesNotContain("<script")
                .contains("Holds 12 oz");

        assertThat(ok(owner.send(
                                "PUT",
                                SELLER + "/offers/" + offerId + "/price",
                                Map.of("price", usd("20.00")),
                                "price-1"))
                        .get("status")
                        .asString())
                .isEqualTo("APPLIED");
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(
                                ok(owner.send("PUT", SELLER + "/offers/" + offerId + "/stock", Map.of("onHand", "10")))
                                        .get("available")
                                        .asString())
                        .isEqualTo("10"));
        JsonNode detail = ok(owner.get(SELLER + "/offers/" + offerId));
        assertThat(detail.get("blockers")).as(detail.toString()).isEmpty();
        assertThat(detail.at("/price/amount").asString()).isEqualTo("20.00");
        JsonNode shelf = ok(owner.send("POST", SELLER + "/offers/on-shelf", Map.of("offerIds", List.of(offerId))));
        assertThat(shelf.get("succeeded").toString()).as(shelf.toString()).contains(offerId);
        assertThat(ok(owner.get(SELLER + "/home")).get("onShelf").asLong()).isEqualTo(1);
    }

    @Test
    @Order(2)
    void anotherSellerCannotTouchTheOffer() throws Exception {
        Map<String, Object> ids = Map.of("offerIds", List.of(offerId));
        error(other.get(SELLER + "/offers/" + offerId), 404, "PRODUCT_OFFER_NOT_FOUND");
        assertThat(other.send("PUT", SELLER + "/offers/" + offerId + "/price", Map.of("price", usd("1.00")), "p-x")
                        .statusCode())
                .isIn(400, 404);
        error(
                other.send("PUT", SELLER + "/offers/" + offerId + "/stock", Map.of("onHand", "0")),
                404,
                "PRODUCT_OFFER_NOT_FOUND");
        for (String action : List.of("off-shelf", "delete")) {
            JsonNode r = ok(other.send("POST", SELLER + "/offers/" + action, ids));
            assertThat(r.get("succeeded")).isEmpty();
            assertThat(r.get("failed")).hasSize(1);
        }
        assertThat(ok(other.get(SELLER + "/offers")).get("total").asLong()).isZero();
        assertThat(ok(owner.get(SELLER + "/offers/" + offerId)).get("status").asString())
                .isEqualTo("ON_SHELF");
        // 产品库是共享的：别的商家找得到同款，可以建自己的报价，删掉也不影响产品
        JsonNode match = ok(other.get(SELLER + "/products/match?keyword=Mug" + tag));
        assertThat(match.at("/0/productId").asString()).isEqualTo(productId);
        assertThat(match.at("/0/listed").asBoolean()).isFalse();
        String second = ok(other.send(
                        "POST",
                        SELLER + "/offers",
                        Map.of("productId", productId, "sellerSku", "OTHER-1", "terms", Map.of("returnable", false))))
                .get("offerId")
                .asString();
        assertThat(ok(other.send("POST", SELLER + "/offers/delete", Map.of("offerIds", List.of(second))))
                        .get("succeeded"))
                .hasSize(1);
        assertThat(ok(owner.get(SELLER + "/offers/" + offerId))
                        .get("productStatus")
                        .asString())
                .isEqualTo("ACTIVE");
    }

    @Test
    @Order(3)
    void buyerOrdersAndTheSellerShips() throws Exception {
        buyer = new Browser();
        buyerLogin(buyer, email("buyer"));
        orderNo = placeAndPay(2);
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(ok(owner.get(SELLER + "/deliveries"))
                                .get("total")
                                .asLong())
                        .isEqualTo(1));
        JsonNode order = ok(owner.get(SELLER + "/orders/" + orderNo));
        itemId = order.at("/lines/0/itemId").asString();
        assertThat(order.at("/receiver/masked").asBoolean()).isFalse();
        assertThat(order.at("/receiver/line1").asString()).isEqualTo("1600 Glenarm Pl");
        assertThat(order.toString()).doesNotContain("@example.test");
        assertThat(auditCount("merchant:order:pii:view")).isEqualTo(1);

        // 客服没有发货权限：地址脱敏，也发不了货
        String serviceEmail = email("service");
        ok(owner.send("POST", SELLER + "/staff", Map.of("email", serviceEmail, "name", "Service", "role", "SERVICE")));
        Browser service = login(serviceEmail);
        JsonNode masked = ok(service.get(SELLER + "/orders/" + orderNo));
        assertThat(masked.at("/receiver/masked").asBoolean()).isTrue();
        assertThat(masked.toString()).doesNotContain("Glenarm", "3035550100");
        error(service.get(SELLER + "/deliveries"), 403, "COMMON_FORBIDDEN");

        // 别的商家看不到，也发不了
        assertThat(other.get(SELLER + "/orders/" + orderNo).statusCode()).isEqualTo(404);
        String deliveryNo = order.at("/deliveries/0/deliveryNo").asString();
        Map<String, Object> ship = Map.of(
                "addressVersion",
                order.at("/deliveries/0/addressVersion").asInt(),
                "packages",
                List.of(Map.of("carrierCode", "USPS", "trackingNo", "9400111899223197428497")));
        assertThat(other.send("POST", SELLER + "/deliveries/" + deliveryNo + "/ship", ship)
                        .statusCode())
                .isEqualTo(404);
        assertThat(ok(owner.get(SELLER + "/orders")).at("/items/0/shipBy").asString())
                .isEqualTo(order.at("/deliveries/0/shipBy").asString());

        // 待复核（改地址、测试单）的发货单商家发不了；平台在发货中心看得到是哪家的，放行后才能发（#1082）
        jdbc.sql("UPDATE delivery_order SET risk_hold = 1 WHERE delivery_no = :no")
                .param("no", deliveryNo)
                .update();
        assertThat(owner.send("POST", SELLER + "/deliveries/" + deliveryNo + "/ship", ship)
                        .statusCode())
                .isGreaterThanOrEqualTo(400);
        JsonNode held = ok(admin.get("/api/admin/v1/fulfillment/deliveries?tab=RISK_HOLD&keyword=" + orderNo));
        assertThat(held.at("/items/0/deliveryNo").asString()).isEqualTo(deliveryNo);
        assertThat(held.at("/items/0/sellerName").asString()).isNotBlank();
        assertThat(ok(admin.get("/api/admin/v1/fulfillment/deliveries?tab=ALL&keyword=" + orderNo))
                        .get("total")
                        .asLong())
                .isZero();
        assertThat(admin.send("POST", "/api/admin/v1/fulfillment/deliveries/" + deliveryNo + "/risk-release", null)
                        .statusCode())
                .isEqualTo(200);
        JsonNode shipped = ok(owner.send("POST", SELLER + "/deliveries/" + deliveryNo + "/ship", ship));
        assertThat(shipped.get("allShipped").asBoolean()).isTrue();
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(ok(owner.get(SELLER + "/orders/" + orderNo))
                                .get("status")
                                .asString())
                        .isEqualTo("SHIPPED"));
        JsonNode after = ok(owner.get(SELLER + "/orders/" + orderNo));
        assertThat(after.at("/packages/0/trackingNo").asString()).isEqualTo("9400111899223197428497");
        assertThat(ok(owner.get(SELLER + "/offers/" + offerId))
                        .at("/stock/available")
                        .asString())
                .isEqualTo("8");
        assertThat(ok(other.get(SELLER + "/orders")).get("total").asLong()).isZero();
    }

    @Test
    @Order(4)
    void sellerInspectsTheReturnAndTheRefundShowsInTheStatement() throws Exception {
        // 承运商轨迹在测试里不推送：直接写签收时间
        LocalDateTime signed = LocalDateTime.now(ZoneOffset.UTC).minusDays(1);
        jdbc.sql("UPDATE order_item SET signed_at = ? WHERE order_no = ?")
                .params(signed, orderNo)
                .update();
        HttpResponse<String> applied = buyer.send(
                "POST",
                "/api/buyer/v1/aftersales",
                Map.of(
                        "orderNo", orderNo,
                        "type", "RETURN_REFUND",
                        "items", List.of(Map.of("itemId", itemId, "quantity", "1")),
                        "reasonCode", "NO_LONGER_NEEDED",
                        "returnMethod", "BUYER_SELF"));
        aftersaleNo = ok(applied).get("aftersaleNo").asString();
        JsonNode list = ok(owner.get(SELLER + "/aftersales"));
        assertThat(list.get("total").asLong()).isEqualTo(1);
        assertThat(ok(other.get(SELLER + "/aftersales")).get("total").asLong()).isZero();
        assertThat(other.get(SELLER + "/aftersales/" + aftersaleNo).statusCode())
                .isEqualTo(404);
        assertThat(list.toString()).doesNotContain("riskFlag");
        JsonNode detail = ok(owner.get(SELLER + "/aftersales/" + aftersaleNo));
        if (detail.get("actions").toString().contains("APPROVE")) {
            ok(owner.send(
                    "POST", SELLER + "/aftersales/" + aftersaleNo + "/approve", Map.of("returnMethod", "BUYER_SELF")));
        }
        // 买家自己寄回时，地址取商家资料里的退货地址；系统记录的内部说明不给商家看（变更 iteration-5 #1074）
        JsonNode sendTo = ok(buyer.get("/api/buyer/v1/aftersales/" + aftersaleNo));
        assertThat(sendTo.at("/returnAddress/line1").asString()).isEqualTo(RETURN_LINE1);
        assertThat(ok(owner.get(SELLER + "/aftersales/" + aftersaleNo))
                        .get("timeline")
                        .toString())
                .doesNotContain("return policy");
        // 平台在商家的单上留言：商家看到的是平台说的（变更 iteration-5 #1067）
        ok(admin.send(
                "POST",
                "/api/admin/v1/aftersales/" + aftersaleNo + "/negotiate",
                Map.of("message", "Platform note " + tag, "internalNote", false)));
        assertThat(ok(owner.get(SELLER + "/aftersales/" + aftersaleNo))
                        .get("timeline")
                        .toString())
                .contains("Platform note " + tag, "PLATFORM");
        assertThat(ok(admin.send("POST", "/api/admin/v1/aftersales/" + aftersaleNo + "/refund-preview", Map.of()))
                        .get("valid")
                        .asBoolean())
                .isTrue();
        ok(buyer.send(
                "POST",
                "/api/buyer/v1/aftersales/" + aftersaleNo + "/return-shipment",
                Map.of("carrierCode", "USPS", "trackingNo", "9400111899223197428480")));
        tx.executeWithoutResult(s -> publisher.publishEvent(new ReturnShipmentSigned(
                DomainEvent.newEventId(),
                aftersaleNo,
                Instant.now(),
                aftersaleNo,
                "PKR" + aftersaleNo,
                Instant.now(),
                "94105",
                null,
                "self.vsmall.2c")));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(ok(owner.get(SELLER + "/home"))
                                .get("returnsToInspect")
                                .asLong())
                        .isEqualTo(1));
        String path = SELLER + "/aftersales/" + aftersaleNo;
        assertThat(ok(owner.send("POST", path + "/refund-preview", Map.of()))
                        .get("valid")
                        .asBoolean())
                .isTrue();
        Map<String, Object> inspect = Map.of("result", "RESELLABLE", "restockItemIds", List.of(itemId));
        assertThat(other.send("POST", path + "/inspect", inspect).statusCode()).isEqualTo(404);
        ok(owner.send("POST", path + "/inspect", inspect));
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(
                                ok(owner.get(path)).at("/summary/status").asString())
                        .isEqualTo("REFUNDED"));

        // 卖 2 件 40 加运费 5，扣点 10%，退 1 件；运费单独一条
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            JsonNode entries = ok(owner.get(SELLER + "/settlement/entries?orderNo=" + orderNo));
            assertThat(entries.get("total").asLong()).as(entries.toString()).isEqualTo(3);
            assertThat(sum(entries, "commission")).isEqualByComparingTo("2.50");
        });
        assertThat(ok(other.get(SELLER + "/settlement/entries")).get("total").asLong())
                .isZero();
        assertThat(ok(owner.get(SELLER + "/settlement/balance")).toString()).contains("USD");
    }

    /** 平台券用在商家商品上、平台代商家退款（变更 iteration-5 #1067）。 */
    @Test
    @Order(5)
    void platformCouponIsSubsidisedAndThePlatformCanRefundForTheSeller() throws Exception {
        String own = coupon("Own " + tag, "3.00", false);
        String site = coupon("Site " + tag, "4.00", true);
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            String claimable = ok(buyer.get("/api/buyer/v1/coupons/claimable?offerId=" + offerId))
                    .toString();
            assertThat(claimable).contains("Site " + tag).doesNotContain("Own " + tag);
        });
        for (String t : List.of(own, site)) {
            ok(buyer.send("POST", "/api/buyer/v1/coupons/claim", Map.of("templateId", t)));
        }
        String no = placeAndPay(1);
        assertThat(jdbc.sql("SELECT discount_amount FROM trade_order WHERE order_no = ?")
                        .param(no)
                        .query(BigDecimal.class)
                        .single())
                .isEqualByComparingTo("4.00");
        // 平台出的 4 元补给商家：收入仍是 20 加运费 5，扣点按 25 算
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            JsonNode entries = ok(owner.get(SELLER + "/settlement/entries?orderNo=" + no));
            assertThat(sum(entries, "income")).as(entries.toString()).isEqualByComparingTo("25.00");
            assertThat(sum(entries, "commission")).isEqualByComparingTo("2.50");
        });

        // 后台订单按商家筛选
        JsonNode orders =
                ok(admin.send("POST", "/api/admin/v1/orders/search", Map.of("sellerId", sellerId, "orderNo", no)));
        assertThat(orders.at("/items/0/sellerId").asString()).isEqualTo(sellerId);
        assertThat(ok(admin.send("POST", "/api/admin/v1/orders/search", Map.of("sellerId", "1", "orderNo", no)))
                        .get("total")
                        .asLong())
                .isZero();
        assertThat(ok(admin.get("/api/admin/v1/merchant/seller-options")).toString())
                .contains("\"" + sellerId + "\"");

        // 平台代商家退款：商家看得到是平台操作，审计记在商家名下
        String item =
                ok(owner.get(SELLER + "/orders/" + no)).at("/lines/0/itemId").asString();
        String refund = ok(admin.send(
                        "POST",
                        "/api/admin/v1/aftersales/seller-refunds",
                        Map.of(
                                "orderNo",
                                no,
                                "items",
                                List.of(Map.of("itemId", item, "quantity", "1")),
                                "reasonCode",
                                "OUT_OF_STOCK",
                                "description",
                                "Seller unreachable")))
                .get("aftersaleNo")
                .asString();
        String list = "/api/admin/v1/aftersales?queue=ALL&orderNo=" + no + "&sellerId=";
        assertThat(ok(admin.get(list + sellerId)).at("/items/0/sellerId").asString())
                .isEqualTo(sellerId);
        assertThat(ok(admin.get(list + "1")).get("total").asLong()).isZero();
        assertThat(ok(admin.get("/api/admin/v1/aftersales/" + refund))
                        .at("/summary/sellerId")
                        .asString())
                .isEqualTo(sellerId);
        assertThat(ok(owner.get(SELLER + "/aftersales/" + refund))
                        .get("timeline")
                        .toString())
                .contains("PLATFORM");
        assertThat(jdbc.sql("SELECT seller_id FROM operation_log WHERE action = 'aftersale:seller-refund'"
                                + " AND target_id = ?")
                        .param(refund)
                        .query(String.class)
                        .single())
                .isEqualTo(sellerId);
        error(admin.get("/api/admin/v1/aftersales/AS-NOPE"), 404, "AFTERSALE_NOT_FOUND");
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            JsonNode entries = ok(owner.get(SELLER + "/settlement/entries?orderNo=" + no));
            assertThat(sum(entries, "income")).as(entries.toString()).isEqualByComparingTo("0");
            assertThat(sum(entries, "commission")).isEqualByComparingTo("0");
        });
        for (String t : List.of(own, site)) {
            ok(admin.send("POST", "/api/admin/v1/promotion/templates/" + t + "/status", Map.of("status", "ENDED")));
        }
    }

    String coupon(String name, String amount, boolean crossSeller) throws Exception {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("name", name);
        t.put("type", "AMOUNT_OFF");
        t.put("purpose", "MARKETING");
        t.put("faceValue", usd(amount));
        t.put("validityType", "RELATIVE");
        t.put("validDays", 30);
        t.put("distribution", "CLAIM");
        t.put("budget", usd("1000.00"));
        t.put("bearer", "PLATFORM");
        t.put("crossSeller", crossSeller);
        String id = adminId("/api/admin/v1/promotion/templates", t);
        ok(admin.send("POST", "/api/admin/v1/promotion/templates/" + id + "/status", Map.of("status", "ACTIVE")));
        return id;
    }

    @Test
    @Order(6)
    void buyersSeeWhoSellsAndUnconfirmedProfilesTakeListingsDown() throws Exception {
        String family = jdbc.sql("SELECT family_id FROM product WHERE id = ?")
                .param(productId)
                .query(String.class)
                .single();
        JsonNode seller = ok(new Browser().get("/api/buyer/v1/product-families/" + family + "?v=" + productId))
                .at("/offers/0/seller");
        assertThat(seller.get("legalName").asString()).isEqualTo("Acme LLC");
        assertThat(seller.get("address").asString()).isEqualTo("1 Main St, San Francisco, CA 94105, US");
        assertThat(seller.get("phone").asString()).isEqualTo("+1 415 555 0100");
        assertThat(seller.get("email").asString()).isEqualToIgnoringCase(ownerEmail);
        assertThat(seller.path("registrationNo").asString("")).as("税号不公示").isEmpty();

        // 刚审核过：不用确认，任务也不动它
        review();
        assertThat(ok(owner.get(SELLER + "/onboarding")).at("/review/dueSoon").asBoolean())
                .isFalse();
        // 到期前 30 天内提醒一次，不重复
        confirmedDaysAgo(340);
        review();
        review();
        await().atMost(Duration.ofSeconds(20)).until(() -> reviewMails() >= 1);
        assertThat(mail.last(ownerEmail.toLowerCase(), "Please confirm").textBody())
                .contains("seller.example.test");
        assertThat(reviewMails()).isEqualTo(1);
        // 到期再提醒，满 10 天才暂停
        confirmedDaysAgo(366);
        jdbc.sql("UPDATE seller SET profile_reminded_at = profile_reminded_at - INTERVAL 20 DAY WHERE id = ?")
                .param(sellerId)
                .update();
        review();
        await().atMost(Duration.ofSeconds(20)).until(() -> reviewMails() == 2);
        review();
        assertThat(sellerStatus()).isEqualTo("ACTIVE");
        jdbc.sql("UPDATE seller SET profile_confirmed_at = profile_confirmed_at - INTERVAL 11 DAY,"
                        + " profile_reminded_at = profile_reminded_at - INTERVAL 11 DAY WHERE id = ?")
                .param(sellerId)
                .update();
        review();
        assertThat(sellerStatus()).isEqualTo("SUSPENDED");
        await().atMost(Duration.ofSeconds(20)).until(() -> offerStatus().equals("OFF_SHELF"));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(mail.sent).anySatisfy(m -> {
                    assertThat(m.to()).isEqualToIgnoringCase(ownerEmail);
                    assertThat(m.subject()).contains("taken down");
                    assertThat(m.textBody()).contains("not confirmed in time");
                }));
        assertThat(ok(admin.get(ADMIN + "/" + sellerId)).at("/review/suspended").asBoolean())
                .isTrue();

        // 确认后恢复经营，商品自己重新上架
        JsonNode confirmed = ok(owner.send("POST", SELLER + "/onboarding/confirm", Map.of()));
        assertThat(confirmed.at("/review/dueSoon").asBoolean()).isFalse();
        assertThat(sellerStatus()).isEqualTo("ACTIVE");
        ok(owner.send("POST", SELLER + "/offers/on-shelf", Map.of("offerIds", List.of(offerId))));
        assertThat(offerStatus()).isEqualTo("ON_SHELF");
    }

    void review() {
        ReflectionTestUtils.invokeMethod(context.getBean("profileReviewService"), "run");
    }

    void confirmedDaysAgo(int days) {
        jdbc.sql("UPDATE seller SET profile_confirmed_at = UTC_TIMESTAMP(3) - INTERVAL ? DAY WHERE id = ?")
                .params(days, sellerId)
                .update();
    }

    long reviewMails() {
        return mail.sent.stream()
                .filter(m -> m.to().equalsIgnoreCase(ownerEmail) && m.subject().startsWith("Please confirm"))
                .count();
    }

    String sellerStatus() {
        return jdbc.sql("SELECT status FROM seller WHERE id = ?")
                .param(sellerId)
                .query(String.class)
                .single();
    }

    String offerStatus() {
        return jdbc.sql("SELECT status FROM offer WHERE id = ?")
                .param(offerId)
                .query(String.class)
                .single();
    }

    @Test
    @Order(7)
    void suspensionTakesEverythingOffTheShelf() throws Exception {
        ok(status(sellerId, "SUSPENDED"));
        assertThat(jdbc.sql("SELECT status FROM offer WHERE id = ?")
                        .param(offerId)
                        .query(String.class)
                        .single())
                .isEqualTo("OFF_SHELF");
        error(owner.get(SELLER + "/offers"), 403, "COMMON_FORBIDDEN");
        // 已有订单照常处理
        ok(owner.get(SELLER + "/orders/" + orderNo));
        ok(status(sellerId, "ACTIVE"));
        assertThat(ok(owner.get(SELLER + "/offers/" + offerId)).get("status").asString())
                .isEqualTo("OFF_SHELF");
    }

    // ---- 步骤 ----

    static Map<String, Object> usd(String amount) {
        return Map.of("amount", amount, "currency", "USD");
    }

    static BigDecimal sum(JsonNode page, String field) {
        BigDecimal total = BigDecimal.ZERO;
        for (JsonNode e : page.get("items")) {
            total = total.add(new BigDecimal(e.get(field).get("amount").asString()));
        }
        return total;
    }

    long auditCount(String action) {
        return jdbc.sql("SELECT COUNT(*) FROM operation_log WHERE action = ? AND target_id = ?")
                .params(action, orderNo)
                .query(Long.class)
                .single();
    }

    String adminId(String path, Map<String, Object> body) throws Exception {
        return ok(admin.send("POST", path, body)).get("id").asString();
    }

    void shipping(Browser b) throws Exception {
        Map<String, Object> from = new LinkedHashMap<>();
        from.put("contactName", "Ann");
        from.put("phone", "+14155550100");
        from.put("line1", "1 Main St");
        from.put("city", "San Francisco");
        from.put("state", "CA");
        from.put("postalCode", "94105");
        from.put("cutoffTime", "14:00");
        from.put("handlingDays", 1);
        JsonNode saved = ok(b.send("PUT", SELLER + "/shipping/ship-from", from));
        assertThat(saved.at("/shipFrom/version").asInt()).isZero();
        Map<String, Object> freight = new LinkedHashMap<>();
        freight.put("chargeMode", "FIXED");
        freight.put("firstFee", usd("5.00"));
        freight.put("regions", List.of(Map.of("regionCodes", List.of("AK", "HI"), "undeliverable", true)));
        JsonNode f = ok(b.send("PUT", SELLER + "/shipping/freight", freight));
        assertThat(f.at("/freight/regions/0/undeliverable").asBoolean()).isTrue();
        // 再改一次要带版本
        freight.put("version", f.at("/freight/version").asInt());
        ok(b.send("PUT", SELLER + "/shipping/freight", freight));
        from.put("version", 0);
        from.put("handlingDays", 2);
        assertThat(ok(b.send("PUT", SELLER + "/shipping/ship-from", from))
                        .at("/shipFrom/handlingDays")
                        .asInt())
                .isEqualTo(2);
    }

    String upload(Browser b) throws Exception {
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10};
        JsonNode t = ok(b.send(
                "POST",
                SELLER + "/products/images",
                Map.of("fileName", "mug.png", "contentType", "image/png", "sizeBytes", png.length)));
        HttpResponse<String> put = b.http.send(
                HttpRequest.newBuilder(URI.create(t.get("putUrl").asString()))
                        .header("Content-Type", "image/png")
                        .PUT(HttpRequest.BodyPublishers.ofByteArray(png))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(put.statusCode()).as(put.body()).isEqualTo(200);
        return t.get("publicUrl").asString();
    }

    HttpResponse<String> submit(Browser b, String sku, String img) throws Exception {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("categoryId", category);
        p.put("title", "Mug" + tag + " Ceramic Mug");
        p.put("images", List.of(img));
        p.put("description", "Holds 12 oz\n<script>alert(1)</script>");
        p.put("bulletPoints", List.of("Dishwasher safe"));
        p.put("attributes", List.of());
        p.put("variants", List.of(Map.of("sellerSku", sku, "options", List.of(), "weight", "1.2")));
        p.put("terms", Map.of("returnable", true, "returnDays", 30));
        return b.send("POST", SELLER + "/products/submissions", p);
    }

    void buyerLogin(Browser b, String email) throws Exception {
        String challenge = ok(b.send("POST", "/api/buyer/v1/auth/otp/send", Map.of("email", email)))
                .get("challengeId")
                .asString();
        String code = await().atMost(Duration.ofSeconds(20))
                .until(
                        () -> mail.sent.stream()
                                .filter(m -> m.to().equals(email))
                                .map(m -> Pattern.compile("\\d{6}").matcher(m.subject()))
                                .filter(Matcher::find)
                                .map(Matcher::group)
                                .findFirst()
                                .orElse(null),
                        c -> c != null);
        ok(b.send(
                "POST",
                "/api/buyer/v1/auth/otp/verify",
                Map.of("challengeId", challenge, "email", email, "code", code)));
    }

    /** 下单并用自签的 Stripe 回调确认支付。 */
    String placeAndPay(int qty) throws Exception {
        HttpResponse<String> address = buyer.send(
                "POST",
                "/api/buyer/v1/addresses",
                Map.of(
                        "address",
                        Map.of(
                                "receiverName", "Return Buyer",
                                "phone", "+13035550100",
                                "country", "US",
                                "region", "CO",
                                "city", "Denver",
                                "line1", "1600 Glenarm Pl",
                                "postalCode", "80202"),
                        "verified",
                        false));
        assertThat(address.statusCode()).as(address.body()).isEqualTo(201);
        String addressId = json.readTree(address.body()).get("id").asString();
        ok(buyer.send("POST", "/api/buyer/v1/cart/items", Map.of("offerId", offerId, "quantity", String.valueOf(qty))));
        List<String> ids = new ArrayList<>();
        ok(buyer.get("/api/buyer/v1/cart")).get("components").forEach(c -> {
            if ("line".equals(c.get("type").asString())) {
                ids.add(c.at("/data/cartItemId").asString());
            }
        });
        JsonNode page = ok(buyer.send(
                "POST",
                "/api/buyer/v1/checkout/sessions",
                Map.of("source", "FROM_CART", "cartItemIds", ids, "addressId", addressId)));
        String pay = page.at("/components/summary/data/payAmount/amount").asString();
        JsonNode placed = ok(buyer.send(
                "POST",
                "/api/buyer/v1/checkout/sessions/" + page.get("sid").asString() + "/submit",
                Map.of(
                        "expectVersion", page.get("version").asLong(),
                        "submitToken",
                                page.at("/components/submitBar/data/submitToken")
                                        .asString(),
                        "expectedPayAmount", usd(pay),
                        "paymentMethod", Map.of("methodType", "CARD", "confirmationRef", "ctoken_seller"))));
        String no = placed.at("/orderNos/0").asString();
        String pi = jdbc.sql(
                        "SELECT t.channel_payment_id FROM pay_transaction t JOIN pay_order o ON o.pay_no = t.pay_no"
                                + " WHERE o.parent_order_no = ? ORDER BY t.attempt_no DESC LIMIT 1")
                .param(placed.get("parentOrderNo").asString())
                .query(String.class)
                .single();
        long cents = new BigDecimal(pay).movePointRight(2).longValueExact();
        webhook("{\"id\":\"evt_" + UUID.randomUUID() + "\",\"object\":\"event\","
                + "\"api_version\":\"2026-09-30.preview\",\"type\":\"payment_intent.succeeded\",\"created\":"
                + Instant.now().getEpochSecond() + ",\"data\":{\"object\":{\"id\":\"" + pi
                + "\",\"object\":\"payment_intent\",\"amount\":" + cents + ",\"amount_received\":" + cents
                + ",\"currency\":\"usd\",\"status\":\"succeeded\",\"latest_charge\":\"ch_" + tag
                + "\",\"metadata\":{}}}}");
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(jdbc.sql("SELECT status FROM trade_order WHERE order_no = ?")
                                .param(no)
                                .query(String.class)
                                .single())
                        .isEqualTo("WAIT_SHIP"));
        return no;
    }

    void webhook(String payload) throws Exception {
        long ts = Instant.now().getEpochSecond();
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String sig = HexFormat.of().formatHex(mac.doFinal((ts + "." + payload).getBytes(StandardCharsets.UTF_8)));
        HttpResponse<String> r = buyer.http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/webhooks/stripe"))
                        .header("Content-Type", "application/json")
                        .header("Stripe-Signature", "t=" + ts + ",v1=" + sig)
                        .POST(HttpRequest.BodyPublishers.ofString(payload))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
    }
}
