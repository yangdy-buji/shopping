package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.agent.api.ReadToolRegistry;
import com.yuanyuan.agent.api.ReadToolRegistry.ToolOutput;
import com.yuanyuan.common.BizException;
import com.yuanyuan.product.api.AttrValue;
import com.yuanyuan.product.api.AttributeType;
import com.yuanyuan.product.api.CatalogAdminApi;
import com.yuanyuan.product.api.DataSource;
import com.yuanyuan.product.api.InputType;
import com.yuanyuan.product.api.MediaInput;
import com.yuanyuan.product.api.ProductType;
import com.yuanyuan.spi.BizContext;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.assertj.core.api.AbstractStringAssert;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.mysql.MySQLContainer;

/**
 * AI 读工具（平台 SPI 计划 N3，设计变更 platform-spi #550–#555）：MySQL + Redis，订单、工单按 SQL 造（收件信息完整：姓名、邮箱、电话、街道、城市、
 * 完整邮编），商品经后台保存接口建，库存与经营汇总按 SQL 造。七个工具经 {@link ReadToolRegistry#run}（唯一出口）调用：
 *
 * <ul>
 *   <li>序列化后的 JSON 逐一断言不含测试买家的姓名、邮箱、电话、街道、城市、完整邮编与卡尾号（{@code doesNotContain}），且含订单号、金额、州；
 *   <li>工单时间线里买家写的联系方式与姓名被掩码，输出标 tainted；
 *   <li>角色只能用代码里给它的工具，入参不合法拒绝。
 * </ul>
 */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AgentReadToolsIntegrationTest {

    static final BizContext BIZ = BizContext.of("self.vsmall.2c");
    static final AtomicLong IDS = new AtomicLong(93_000_000L);

    static final String BUYER_NAME = "Marisol Quintanilla";
    static final String BUYER_FIRST = "Marisol";
    static final String BUYER_LAST = "Quintanilla";
    static final String BUYER_EMAIL = "marisol.quintanilla@example.test";
    static final String BUYER_PHONE = "+14155550147";
    static final String BUYER_PHONE_LOCAL = "555-0147";
    static final String BUYER_STREET = "1847 Larkspur Avenue";
    static final String BUYER_LINE2 = "Unit 12B";
    static final String BUYER_CITY = "Sausalito";
    static final String BUYER_ZIP = "94965";
    static final String CARD_LAST4 = "4242";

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
    }

    @Autowired
    ReadToolRegistry tools;

    @Autowired
    CatalogAdminApi catalog;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    MeterRegistry meters;

    String orderNo;
    String parentNo;
    String caseNo;
    long productId;
    long offerId;

    @BeforeAll
    void seed() {
        long tag = IDS.incrementAndGet();
        parentNo = "N3P" + tag;
        orderNo = "N3O" + tag;
        offerId = 930_001L;
        long category = catalog.saveCategory(new CatalogAdminApi.SaveCategoryCommand(
                null, 0, "N3 Trays", 0, null, null, null, List.of(), null, null));
        long attr = catalog.saveAttribute(new CatalogAdminApi.SaveAttributeCommand(
                null, "n3_material", "Material", AttributeType.NORMAL, InputType.TEXT, null, List.of()));
        catalog.saveCategoryTemplate(category, List.of(new CatalogAdminApi.CategoryAttrItem(attr, false, false, 0)));
        long family = catalog.saveFamily(new CatalogAdminApi.SaveFamilyCommand(
                null, null, category, null, "N3 Tray Family", null, List.of(), List.of(), 1));
        productId = catalog.saveProduct(new CatalogAdminApi.SaveProductCommand(
                        null,
                        null,
                        null,
                        family,
                        ProductType.GOODS,
                        null,
                        null,
                        "N3-1",
                        "Walnut serving tray",
                        List.of(),
                        List.of(new AttrValue(attr, null, "Walnut", null)),
                        "https://static.example.test/n3/1.jpg",
                        List.of(new MediaInput("IMAGE", "https://static.example.test/n3/1-a.jpg", "front")),
                        "<p>Serving tray</p>",
                        null,
                        null,
                        null,
                        null,
                        null,
                        DataSource.PLATFORM,
                        List.of("Solid walnut"),
                        List.of("1 x tray"),
                        null,
                        1))
                .productId();

        LocalDateTime paid = LocalDateTime.now(ZoneOffset.UTC).minusDays(1);
        String receiver = "{\"name\":\"" + BUYER_NAME + "\",\"phone\":\"" + BUYER_PHONE + "\",\"email\":\""
                + BUYER_EMAIL
                + "\",\"line1\":\"" + BUYER_STREET + "\",\"line2\":\"" + BUYER_LINE2 + "\",\"city\":\"" + BUYER_CITY
                + "\",\"state\":\"CA\",\"zip\":\"" + BUYER_ZIP
                + "\",\"country\":\"US\",\"verified\":true,\"poBox\":false,"
                + "\"military\":false,\"residential\":true,\"normalizedHash\":\"n3hash\"}";
        jdbc.sql("INSERT INTO parent_order (id, parent_order_no, user_id, source, total_item_amount, total_pay_amount,"
                        + " pay_status, pay_no, pay_deadline, paid_at, submit_token, created_at, updated_at)"
                        + " VALUES (?, ?, 930777, 'CART', 40.00, 43.30, 'PAID', ?, ?, ?, ?, ?, ?)")
                .params(IDS.incrementAndGet(), parentNo, "N3PAY" + tag, paid, paid, "n3st" + tag, paid, paid)
                .update();
        jdbc.sql(
                        "INSERT INTO trade_order (id, order_no, parent_order_no, user_id, seller_id, shop_id, fulfillment_type,"
                                + " split_key, warehouse_id, delivery_by, status, flow_code, order_flow_type, flow_version, stage,"
                                + " stage_entered_at, item_amount, freight_amount, pay_amount, pay_no, paid_at, receiver_snapshot,"
                                + " created_at, updated_at) VALUES (?, ?, ?, 930777, 1, 1, 'PHYSICAL', 'g', 1, 'PLATFORM', 'WAIT_SHIP',"
                                + " 'BUILTIN_V1', 'PHYSICAL_PLATFORM', 1, 'WAIT_SHIP', ?, 40.00, 0.00, 43.30, ?, ?, ?, ?, ?)")
                .params(IDS.incrementAndGet(), orderNo, parentNo, paid, "N3PAY" + tag, paid, receiver, paid, paid)
                .update();
        long itemId = IDS.incrementAndGet();
        jdbc.sql("INSERT INTO order_item (item_id, order_no, seller_id, product_id, offer_id, item_type, title,"
                        + " product_snapshot, offer_snapshot, unit_price, regular_price, price_source, price_version, quantity,"
                        + " item_amount, discount_amount, tax_amount, pay_amount, after_sale_policy, created_at, updated_at)"
                        + " VALUES (?, ?, 1, ?, ?, 'GOODS', 'Walnut serving tray', '{}', '{}', 20.00, 20.00, 'LIST', 1, 2,"
                        + " 40.00, 0.00, 3.30, 43.30, ?, ?, ?)")
                .params(
                        itemId,
                        orderNo,
                        productId,
                        offerId,
                        "{\"returnDays\":30,\"refundOnly\":false,\"freeReturn\":false,\"policyVersion\":\"v1\"}",
                        paid,
                        paid)
                .update();
        amount(itemId, "ITEM_PRICE", "40.00");
        amount(itemId, "TAX", "3.30");

        jdbc.sql(
                        "INSERT INTO stock (id, seller_id, offer_id, product_id, warehouse_id, available, locked, committed, defective,"
                                + " safety_stock, in_stock, version, created_at, updated_at)"
                                + " VALUES (?, 1, ?, ?, 1, 37, 2, 0, 0, 1, 1, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .params(IDS.incrementAndGet(), offerId, productId)
                .update();

        LocalDate day = LocalDate.now(ZoneId.of("America/Los_Angeles")).minusDays(1);
        jdbc.sql("INSERT INTO report_daily_seller_category (biz_date, seller_id, category_id, biz_code, paid_orders,"
                        + " paid_units, gmv, paid_amount, refund_amount, buyers, currency, updated_at)"
                        + " VALUES (?, 1, ?, 'self.vsmall.2c', 1, 2, 40.00, 40.00, 0.00, 1, 'USD', UTC_TIMESTAMP(3))")
                .params(day, category)
                .update();

        long caseId = IDS.incrementAndGet();
        caseNo = "N3CS" + caseId;
        jdbc.sql("INSERT INTO cs_case (id, case_no, request_id, `type`, channel, requester_type, requester_id,"
                        + " parent_order_no, order_no, queue_code, status, subject, created_at, updated_at)"
                        + " VALUES (?, ?, ?, 'INQUIRY', 'WEB', 'BUYER', 930777, ?, ?, 'GENERAL', 'NEW', ?,"
                        + " UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .params(caseId, caseNo, "n3-" + caseId, parentNo, orderNo, "Where is my tray? - " + BUYER_NAME)
                .update();
        jdbc.sql(
                        "INSERT INTO cs_case_event (id, case_no, event_type, actor_type, actor_id, content, visible_to, created_at)"
                                + " VALUES (?, ?, 'CREATED', 'BUYER', 930777, ?, 'ALL', UTC_TIMESTAMP(3))")
                .params(
                        IDS.incrementAndGet(),
                        caseNo,
                        "Hi, this is " + BUYER_FIRST + ". Please call " + BUYER_PHONE + " or write to " + BUYER_EMAIL
                                + ". Deliver to " + BUYER_STREET + ", " + BUYER_CITY + " " + BUYER_ZIP
                                + ". My card 4242 4242 4242 " + CARD_LAST4 + " was charged.")
                .update();
    }

    void amount(long itemId, String type, String amount) {
        jdbc.sql(
                        "INSERT INTO order_amount_detail (id, parent_order_no, order_no, item_id, type, amount, bearer, source_id,"
                                + " created_at) VALUES (?, ?, ?, ?, ?, ?, NULL, '', UTC_TIMESTAMP(3))")
                .params(IDS.incrementAndGet(), parentNo, orderNo, itemId, type, new BigDecimal(amount))
                .update();
    }

    ToolOutput run(String role, String tool, String input) {
        return tools.run(role, tool, input, BIZ);
    }

    static AbstractStringAssert<?> assertNoBuyerPii(ToolOutput out) {
        return assertThat(out.json())
                .as(out.tool())
                .doesNotContain(BUYER_NAME)
                .doesNotContain(BUYER_FIRST)
                .doesNotContain(BUYER_LAST)
                .doesNotContain(BUYER_EMAIL)
                .doesNotContain(BUYER_PHONE)
                .doesNotContain(BUYER_PHONE_LOCAL)
                .doesNotContain("4155550147")
                .doesNotContain(BUYER_STREET)
                .doesNotContain("Larkspur")
                .doesNotContain(BUYER_LINE2)
                .doesNotContain(BUYER_CITY)
                // 邮编按独立数字串查：雪花 id 里偶尔恰好含 94965，按子串查会随机失败
                .doesNotContainPattern("(?<![0-9])" + BUYER_ZIP + "(?![0-9])")
                .doesNotContain("4242 4242 4242");
    }

    @Test
    void ordersGetHasNoBuyerPiiButKeepsOrderAmountsAndState() {
        ToolOutput out = run("cs", "orders.get", "{\"orderNo\":\"" + orderNo + "\"}");

        assertNoBuyerPii(out)
                .contains("\"orderNo\":\"" + orderNo + "\"")
                .contains("\"shipToState\":\"CA\"")
                .contains("\"shipToZip3\":\"949\"")
                .contains("\"value\":\"43.30\"")
                .contains("\"value\":\"20.00\"")
                .contains("Walnut serving tray")
                .doesNotContain("receiver")
                .doesNotContain("paymentMethod");
        assertThat(out.redactions()).as("白名单字段不应触发出口脱敏").isZero();
        assertThat(out.tainted()).isFalse();
    }

    @Test
    void ordersSearchHasNoBuyerIdentifier() {
        ToolOutput out = run("finance", "orders.search", "{\"orderNo\":\"" + orderNo + "\"}");

        assertNoBuyerPii(out)
                .contains("\"orderNo\":\"" + orderNo + "\"")
                .contains("\"value\":\"43.30\"")
                .doesNotContain("buyer")
                .doesNotContain("m***@");
    }

    @Test
    void casesAreMaskedAndTainted() {
        ToolOutput get = run("cs", "cases.get", "{\"caseNo\":\"" + caseNo + "\"}");
        assertNoBuyerPii(get)
                .contains("\"caseNo\":\"" + caseNo + "\"")
                .contains("\"orderNo\":\"" + orderNo + "\"")
                .contains("was charged")
                .contains("Where is my tray?");
        assertThat(get.tainted()).isTrue();

        ToolOutput search = run("order-steward", "cases.search", "{\"statuses\":[\"NEW\"]}");
        assertNoBuyerPii(search).contains("\"caseNo\":\"" + caseNo + "\"");
        assertThat(search.tainted()).isTrue();
    }

    @Test
    void productsInventoryAndReportsGoThroughTheirApis() {
        ToolOutput product = run("selector", "products.get", "{\"productId\":" + productId + "}");
        assertNoBuyerPii(product)
                .contains("\"productId\":" + productId)
                .contains("Walnut serving tray")
                .contains("\"status\":");

        ToolOutput stock = run("order-steward", "inventory.get", "{\"offerIds\":[" + offerId + "]}");
        assertNoBuyerPii(stock)
                .contains("\"offerId\":" + offerId)
                .contains("\"available\":\"37\"")
                .contains("\"warehouseCode\":\"OAK1\"");

        LocalDate day = LocalDate.now(ZoneId.of("America/Los_Angeles")).minusDays(1);
        ToolOutput report = run("finance", "reports.dashboard", "{\"businessDay\":\"" + day + "\"}");
        assertNoBuyerPii(report)
                .contains("\"businessDay\":\"" + day + "\"")
                .contains("\"paidOrders\":1")
                .contains("\"value\":\"40.00\"");
    }

    @Test
    void rolesOnlySeeTheirToolsAndBadInputIsRejected() {
        assertThat(tools.all())
                .extracting(ReadToolRegistry.ToolDescriptor::name)
                .containsExactly(
                        "cases.get",
                        "cases.search",
                        "inventory.get",
                        "orders.get",
                        "orders.search",
                        "products.get",
                        "reports.dashboard");
        assertThat(tools.forRole("finance"))
                .extracting(ReadToolRegistry.ToolDescriptor::name)
                .containsExactly("orders.get", "orders.search", "reports.dashboard");
        assertThat(tools.forRole("nobody")).isEmpty();

        assertThat(code(() -> run("marketer", "cases.get", "{\"caseNo\":\"" + caseNo + "\"}")))
                .isEqualTo("AGT_TOOL_NOT_ALLOWED");
        assertThat(code(() -> run("cs", "orders.delete", "{}"))).isEqualTo("AGT_TOOL_NOT_FOUND");
        assertThat(code(() -> run("cs", "orders.get", "{\"orderNo\":"))).isEqualTo("AGT_TOOL_INVALID_INPUT");
        assertThat(code(() -> run("cs", "orders.get", "{\"orderNo\":\"x\",\"email\":\"a@b.co\"}")))
                .isEqualTo("AGT_TOOL_INVALID_INPUT");
        assertThat(code(() -> run("cs", "orders.get", "{}"))).isEqualTo("AGT_TOOL_INVALID_INPUT");
    }

    @Test
    void redactionAtTheExitIsCountedPerTool() {
        double before = redacted("cases.get");
        run("cs", "cases.get", "{\"caseNo\":\"" + caseNo + "\"}");
        // 工单的自由文本在工具里已掩码，出口不再发现个人信息：计数不变
        assertThat(redacted("cases.get")).isEqualTo(before);
    }

    double redacted(String tool) {
        var c = meters.find("shop.agent.tool_redacted").tag("tool", tool).counter();
        return c == null ? 0 : c.count();
    }

    static String code(Runnable r) {
        BizException e = catchThrowableOfType(BizException.class, r::run);
        assertThat(e).as("expected BizException").isNotNull();
        return e.code();
    }
}
