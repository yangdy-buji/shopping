package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.aftersale.api.AftersaleAction;
import com.yuanyuan.aftersale.api.AftersaleAdminApi;
import com.yuanyuan.aftersale.api.AftersaleBuyerApi;
import com.yuanyuan.aftersale.api.AftersaleDetailView;
import com.yuanyuan.aftersale.api.AftersaleListQuery;
import com.yuanyuan.aftersale.api.AftersaleQueryApi;
import com.yuanyuan.aftersale.api.AftersaleQueue;
import com.yuanyuan.aftersale.api.AftersaleSellerApi;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.aftersale.api.AftersaleView;
import com.yuanyuan.aftersale.api.GiftChoice;
import com.yuanyuan.aftersale.api.GiftHandling;
import com.yuanyuan.aftersale.api.InspectResult;
import com.yuanyuan.aftersale.api.ItemAmount;
import com.yuanyuan.aftersale.api.ItemApply;
import com.yuanyuan.aftersale.api.ReturnLabelView;
import com.yuanyuan.aftersale.api.ReturnMethod;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.events.aftersale.AftersaleClosed;
import com.yuanyuan.events.aftersale.AftersaleCreated;
import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.aftersale.AftersaleReshipped;
import com.yuanyuan.events.aftersale.AftersaleStatusChanged;
import com.yuanyuan.events.fulfillment.InterceptLineOutcome;
import com.yuanyuan.events.fulfillment.InterceptResult;
import com.yuanyuan.events.fulfillment.LineQuantity;
import com.yuanyuan.events.fulfillment.OrderShipped;
import com.yuanyuan.events.fulfillment.PackageLost;
import com.yuanyuan.events.fulfillment.PackageRecovered;
import com.yuanyuan.events.fulfillment.PackageReturnedToSender;
import com.yuanyuan.events.fulfillment.ReshipDeliveryShipped;
import com.yuanyuan.events.fulfillment.ReturnShipmentException;
import com.yuanyuan.events.fulfillment.ReturnShipmentScanned;
import com.yuanyuan.events.fulfillment.ReturnShipmentSigned;
import com.yuanyuan.events.fulfillment.ReturnToSenderReceived;
import com.yuanyuan.events.fulfillment.ShipmentCancelRequired;
import com.yuanyuan.events.fulfillment.ShipmentDelayed;
import com.yuanyuan.events.fulfillment.ShipmentPickedUp;
import com.yuanyuan.events.fulfillment.TrackingNotActivated;
import com.yuanyuan.events.payment.RefundFailed;
import com.yuanyuan.events.payment.RefundSucceeded;
import com.yuanyuan.events.trade.OrderCancelRequested;
import com.yuanyuan.events.trade.OrderClosed;
import com.yuanyuan.events.trade.OrderRecallRefundRequired;
import com.yuanyuan.fulfillment.api.Direction;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.fulfillment.api.PackageStatus;
import com.yuanyuan.fulfillment.api.TrackStatus;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.payment.api.RefundStatus;
import com.yuanyuan.promotion.api.PromotionCalcApi;
import com.yuanyuan.user.api.RiskAdminApi;
import com.yuanyuan.user.api.RiskApi;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 售后切片端到端（MySQL + Redis）：订单按交易表结构直接落库，可退余额经交易真实的 TradeInternalApi
 * 读交易表；履约、营销、库存、支付用 {@link AftersaleTestDoubles}（@Primary），支付结果与履约轨迹由测试按事件目录发布。
 * 覆盖：未发货仅退款（拦截成功 / 部分失败 / 全部失败 / 待回执）、冷静期取消与运费全退、交易退款账本与关单、退货退款（预付面单、首扫即退、
 * 补验收回补）、自寄与签收风控、验收调低、退款失败与重试、政策外审核（试算四层上限、拒绝、修改重提、追加运费）、INR（自动 / 转客服 / 过早）、
 * 丢件选择补发 / 无货转退款、退回发件人、系统事件（FTC、召回、免审资格）、赠品扣减、超时任务（关闭、转客服、自动验收、自动同意）、
 * 客服代客与强制退款、卖家主动退款、退款滥用名单。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AftersaleFlowIntegrationTest {

    static final AftersaleTestDoubles.Fulfillment FULFILLMENT = new AftersaleTestDoubles.Fulfillment();
    static final AftersaleTestDoubles.Promotion PROMOTION = new AftersaleTestDoubles.Promotion();
    static final AftersaleTestDoubles.Payment PAYMENT = new AftersaleTestDoubles.Payment();
    static final AtomicLong IDS = new AtomicLong(9_100_000_000L);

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
        FulfillmentApi aftersaleFulfillment(ApplicationContext ctx) {
            return FULFILLMENT.create(AftersaleTestDoubles.real(ctx, FulfillmentApi.class));
        }

        @Bean
        @Primary
        PromotionCalcApi aftersalePromotion(ApplicationContext ctx) {
            return PROMOTION.create(AftersaleTestDoubles.real(ctx, PromotionCalcApi.class));
        }

        @Bean
        AftersaleTestDoubles.Stock aftersaleStockDouble(JdbcClient jdbc) {
            return new AftersaleTestDoubles.Stock(jdbc);
        }

        @Bean
        @Primary
        StockApi aftersaleStock(ApplicationContext ctx, AftersaleTestDoubles.Stock stock) {
            return stock.create(AftersaleTestDoubles.real(ctx, StockApi.class));
        }

        @Bean
        @Primary
        PaymentApi aftersalePayment(ApplicationContext ctx) {
            return PAYMENT.create(AftersaleTestDoubles.real(ctx, PaymentApi.class));
        }

        @Bean
        Events aftersaleEvents() {
            return new Events();
        }
    }

    /** 只记录售后与交易事件。 */
    static class Events {
        final List<DomainEvent> received = new CopyOnWriteArrayList<>();

        @RecordedAfterCommit
        public void on(AftersaleCreated e) {
            received.add(e);
        }

        @RecordedAfterCommit
        public void on(AftersaleStatusChanged e) {
            received.add(e);
        }

        @RecordedAfterCommit
        public void on(AftersaleRefunded e) {
            received.add(e);
        }

        @RecordedAfterCommit
        public void on(AftersaleClosed e) {
            received.add(e);
        }

        @RecordedAfterCommit
        public void on(AftersaleReshipped e) {
            received.add(e);
        }

        @RecordedAfterCommit
        public void on(OrderClosed e) {
            received.add(e);
        }

        <T> List<T> of(Class<T> type) {
            return received.stream().filter(type::isInstance).map(type::cast).toList();
        }
    }

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    ApplicationEventPublisher publisher;

    @Autowired
    ApplicationContext ctx;

    @Autowired
    AftersaleBuyerApi buyer;

    @Autowired
    AftersaleSellerApi seller;

    @Autowired
    AftersaleAdminApi admin;

    @Autowired
    AftersaleQueryApi query;

    @Autowired
    RiskApi risk;

    @Autowired
    RiskAdminApi riskAdmin;

    @Autowired
    AftersaleTestDoubles.Stock stock;

    /** 客服已是真实实现（切片 5）：转客服的系统工单从 cs_case 读取。 */
    record OpenedCase(String sourceType, String aftersaleNo) {}

    List<OpenedCase> openedCases() {
        return jdbc.sql("SELECT source_type, aftersale_no FROM cs_case WHERE channel = 'SYSTEM'")
                .query((rs, i) -> new OpenedCase(rs.getString(1), rs.getString(2)))
                .list();
    }

    @Autowired
    Events events;

    // ---------------------------------------------------------------- 订单种子（交易表结构）

    /** 订单行种子：price 为单价，tax 为整行税；gift = 赠品行（原价冲减为 0）。 */
    record Line(long itemId, String type, int qty, String price, String tax) {}

    record Seeded(String orderNo, String parentOrderNo, long userId, List<Long> itemIds) {}

    Seeded seed(long userId, String status, Instant shippedAt, Instant signedAt, String freight, Line... lines) {
        String tag = String.valueOf(IDS.incrementAndGet());
        String parent = "P" + tag;
        String orderNo = "O" + tag;
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        LocalDateTime paid = now.minusDays(10);
        BigDecimal itemAmount = BigDecimal.ZERO;
        BigDecimal pay = new BigDecimal(freight);
        for (Line l : lines) {
            BigDecimal amt = new BigDecimal(l.price()).multiply(BigDecimal.valueOf(l.qty()));
            itemAmount = itemAmount.add(amt);
            pay = pay.add("GIFT".equals(l.type()) ? BigDecimal.ZERO : amt.add(new BigDecimal(l.tax())));
        }
        jdbc.sql("INSERT INTO parent_order (id, parent_order_no, user_id, source, total_item_amount, total_pay_amount,"
                        + " pay_status, pay_no, pay_deadline, paid_at, submit_token, created_at, updated_at)"
                        + " VALUES (?, ?, ?, 'CART', ?, ?, 'PAID', ?, ?, ?, ?, ?, ?)")
                .params(
                        IDS.incrementAndGet(),
                        parent,
                        userId,
                        itemAmount,
                        pay,
                        "PAY" + tag,
                        paid,
                        paid,
                        "st" + tag,
                        paid,
                        paid)
                .update();
        jdbc.sql(
                        "INSERT INTO trade_order (id, order_no, parent_order_no, user_id, seller_id, shop_id, fulfillment_type,"
                                + " split_key, warehouse_id, delivery_by, status, flow_code, order_flow_type, flow_version, stage,"
                                + " stage_entered_at, item_amount, freight_amount, pay_amount, pay_no, paid_at, shipped_at,"
                                + " promised_delivery_to, created_at, updated_at) VALUES (?, ?, ?, ?, 1, 1, 'PHYSICAL', 'g', 77,"
                                + " 'PLATFORM', ?, 'BUILTIN_V1', 'PHYSICAL_PLATFORM', 1, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(
                        IDS.incrementAndGet(),
                        orderNo,
                        parent,
                        userId,
                        status,
                        status,
                        paid,
                        itemAmount,
                        new BigDecimal(freight),
                        pay,
                        "PAY" + tag,
                        paid,
                        shippedAt == null ? null : LocalDateTime.ofInstant(shippedAt, ZoneOffset.UTC),
                        LocalDate.now().minusDays(3),
                        paid,
                        paid)
                .update();
        List<Long> ids = new ArrayList<>();
        for (Line l : lines) {
            boolean gift = "GIFT".equals(l.type());
            BigDecimal amt = new BigDecimal(l.price()).multiply(BigDecimal.valueOf(l.qty()));
            BigDecimal linePay = gift ? BigDecimal.ZERO : amt.add(new BigDecimal(l.tax()));
            jdbc.sql(
                            "INSERT INTO order_item (item_id, order_no, seller_id, product_id, offer_id, item_type, gift_line_key,"
                                    + " gift_promotion_id, title, product_snapshot, offer_snapshot, unit_price, regular_price,"
                                    + " price_source, price_version, quantity, item_amount, discount_amount, tax_amount, pay_amount,"
                                    + " after_sale_policy, signed_at, created_at, updated_at) VALUES (?, ?, 1, ?, ?, ?, ?, ?, ?,"
                                    + " '{}', '{}', ?, ?, 'LIST', 1, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                    .params(
                            l.itemId(),
                            orderNo,
                            l.itemId() + 500,
                            l.itemId() + 900,
                            l.type(),
                            gift ? "gk" + l.itemId() : null,
                            gift ? 31L : null,
                            "Item " + l.itemId(),
                            gift ? BigDecimal.ZERO : new BigDecimal(l.price()),
                            new BigDecimal(l.price()),
                            BigDecimal.valueOf(l.qty()),
                            amt,
                            gift ? amt : BigDecimal.ZERO,
                            gift ? BigDecimal.ZERO : new BigDecimal(l.tax()),
                            linePay,
                            "{\"returnDays\":30,\"refundOnly\":false,\"freeReturn\":false,\"policyVersion\":\"v1\"}",
                            signedAt == null ? null : LocalDateTime.ofInstant(signedAt, ZoneOffset.UTC),
                            paid,
                            paid)
                    .update();
            detail(parent, orderNo, l.itemId(), "ITEM_PRICE", amt.toPlainString(), "", null);
            if (gift) {
                detail(parent, orderNo, l.itemId(), "GIFT_PROMO", amt.negate().toPlainString(), "31", "SELLER");
            } else if (new BigDecimal(l.tax()).signum() > 0) {
                detail(parent, orderNo, l.itemId(), "TAX", l.tax(), "", null);
            }
            ids.add(l.itemId());
        }
        if (new BigDecimal(freight).signum() > 0) {
            detail(parent, orderNo, null, "FREIGHT", freight, "", null);
        }
        return new Seeded(orderNo, parent, userId, ids);
    }

    void detail(String parent, String orderNo, Long itemId, String type, String amount, String source, String bearer) {
        jdbc.sql(
                        "INSERT INTO order_amount_detail (id, parent_order_no, order_no, item_id, type, amount, bearer, source_id,"
                                + " created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(3))")
                .params(IDS.incrementAndGet(), parent, orderNo, itemId, type, new BigDecimal(amount), bearer, source)
                .update();
    }

    long nextItem() {
        return IDS.incrementAndGet();
    }

    long nextUser() {
        return IDS.incrementAndGet();
    }

    static Instant daysAgo(int d) {
        return Instant.now().minus(Duration.ofDays(d));
    }

    // ---------------------------------------------------------------- 工具

    void publish(DomainEvent e) {
        tx.executeWithoutResult(s -> publisher.publishEvent(e));
    }

    String status(String no) {
        return jdbc.sql("SELECT status FROM aftersale_order WHERE aftersale_no = ?")
                .param(no)
                .query(String.class)
                .single();
    }

    Map<String, Object> row(String no) {
        return jdbc.sql("SELECT * FROM aftersale_order WHERE aftersale_no = ?")
                .param(no)
                .query()
                .singleRow();
    }

    void awaitStatus(String no, AftersaleStatus s) {
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(status(no)).isEqualTo(s.name()));
    }

    /** 等支付受理（退款单号回填），再按事件目录发 RefundSucceeded。 */
    void refundSucceeds(String no) {
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(row(no).get("refund_no")).isNotNull());
        Map<String, Object> r = row(no);
        publish(new RefundSucceeded(
                DomainEvent.newEventId(),
                no,
                Instant.now(),
                (String) r.get("refund_no"),
                "AFTERSALE",
                (String) r.get("pay_no"),
                (String) r.get("parent_order_no"),
                "TXN",
                Money.usd((BigDecimal) r.get("refund_total")),
                "ONLINE",
                Instant.now(),
                "self.vsmall.2c"));
        awaitStatus(no, AftersaleStatus.REFUNDED);
    }

    String aftersaleOfOrder(String orderNo) {
        return await().atMost(Duration.ofSeconds(20))
                .until(
                        () -> jdbc.sql(
                                        "SELECT aftersale_no FROM aftersale_order WHERE order_no = ? ORDER BY created_at DESC,"
                                                + " id DESC LIMIT 1")
                                .param(orderNo)
                                .query(String.class)
                                .optional()
                                .orElse(null),
                        v -> v != null);
    }

    BigDecimal refundTotal(String no) {
        return (BigDecimal) row(no).get("refund_total");
    }

    static ItemApply item(long itemId, int qty) {
        return new ItemApply(itemId, Quantity.of(qty), null);
    }

    static String rid() {
        return UUID.randomUUID().toString();
    }

    void runJob(String method) throws Exception {
        Class<?> type = Class.forName("com.yuanyuan.aftersale.application.AftersaleJobs");
        Object job = ctx.getAutowireCapableBeanFactory().createBean(type);
        Method m = type.getDeclaredMethod(method);
        m.setAccessible(true);
        m.invoke(job);
    }

    void expire(String no) {
        jdbc.sql("UPDATE aftersale_order SET node_deadline_at = ? WHERE aftersale_no = ?")
                .params(LocalDateTime.now(ZoneOffset.UTC).minusMinutes(5), no)
                .update();
    }

    // ================================================================ 1. 未发货仅退款与付款后取消

    @Test
    @Order(1)
    void unshippedRefundInterceptsFirstThenRefundsAndRestores() {
        long user = nextUser();
        long a = nextItem();
        long b = nextItem();
        Seeded o = seed(
                user,
                "WAIT_SHIP",
                null,
                null,
                "5.00",
                new Line(a, "GOODS", 2, "20.00", "2.40"),
                new Line(b, "GOODS", 1, "10.00", "0.60"));

        AftersaleBuyerApi.EligibilityView ev =
                buyer.checkEligibility(new AftersaleBuyerApi.EligibilityQuery(user, o.orderNo(), a));
        assertThat(ev.allowedTypes()).containsExactly(AftersaleType.REFUND_ONLY_UNSHIPPED);
        assertThat(ev.maxRefundable()).isEqualTo(Money.usd("42.40"));
        // 按件预估与 apply 同一算法：1 件 = 行实付一半，全部 = 行余额（变更 iteration-5 #744）
        assertThat(ev.refundByQuantity()).containsExactly(Money.usd("21.20"), Money.usd("42.40"));
        assertThat(ev.reasons())
                .extracting(AftersaleBuyerApi.ReasonOption::code)
                .contains("CHANGED_MIND");
        assertThatThrownBy(
                        () -> buyer.checkEligibility(new AftersaleBuyerApi.EligibilityQuery(user + 1, o.orderNo(), a)))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_ORDER_NOT_FOUND");

        // 件数只收整数：0.5 件不建单（cn-#75）
        assertThatThrownBy(() -> buyer.apply(new AftersaleBuyerApi.ApplyAftersaleCommand(
                        rid(),
                        user,
                        o.orderNo(),
                        AftersaleType.REFUND_ONLY_UNSHIPPED,
                        List.of(new ItemApply(a, Quantity.of("0.5"), null)),
                        List.of(),
                        "CHANGED_MIND",
                        null,
                        List.of(),
                        null)))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_QUANTITY_EXCEEDED")
                .hasFieldOrPropertyWithValue("messageKey", "AFTERSALE_QUANTITY_EXCEEDED.wholeNumber");

        String req = rid();
        AftersaleView v = buyer.apply(new AftersaleBuyerApi.ApplyAftersaleCommand(
                req,
                user,
                o.orderNo(),
                AftersaleType.REFUND_ONLY_UNSHIPPED,
                List.of(item(a, 1)),
                List.of(),
                "CHANGED_MIND",
                "oops",
                List.of(),
                null));
        // 拦截同步成功 → 退款中（先锁货再退钱）；重复请求返回同一张单
        assertThat(v.status()).isEqualTo(AftersaleStatus.REFUNDING);
        assertThat(buyer.apply(new AftersaleBuyerApi.ApplyAftersaleCommand(
                                req,
                                user,
                                o.orderNo(),
                                AftersaleType.REFUND_ONLY_UNSHIPPED,
                                List.of(item(a, 1)),
                                List.of(),
                                "CHANGED_MIND",
                                null,
                                List.of(),
                                null))
                        .aftersaleNo())
                .isEqualTo(v.aftersaleNo());
        assertThat(FULFILLMENT.calls.stream().anyMatch(c -> c.method().equals("holdDelivery")))
                .isTrue();
        // 同一行有进行中的售后单
        assertThatThrownBy(() -> buyer.apply(new AftersaleBuyerApi.ApplyAftersaleCommand(
                        rid(),
                        user,
                        o.orderNo(),
                        AftersaleType.REFUND_ONLY_UNSHIPPED,
                        List.of(item(a, 1)),
                        List.of(),
                        "CHANGED_MIND",
                        null,
                        List.of(),
                        null)))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_ITEM_LOCKED");
        assertThat(refundTotal(v.aftersaleNo())).isEqualByComparingTo("21.20"); // 42.40 × 1 ÷ 2
        refundSucceeds(v.aftersaleNo());

        // 回补原分配仓（可售）、交易退款账本、refund_status 部分退款
        assertThat(stock.restored).anySatisfy(r -> {
            assertThat(r.aftersaleNo()).isEqualTo(v.aftersaleNo());
            assertThat(r.warehouseId()).isEqualTo(77L);
            assertThat(r.resellable()).isTrue();
        });
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(jdbc.sql("SELECT refund_status FROM trade_order WHERE order_no = ?")
                                .param(o.orderNo())
                                .query(String.class)
                                .single())
                        .isEqualTo("PARTIAL"));
        assertThat(jdbc.sql("SELECT SUM(amount) FROM order_refund_detail WHERE biz_no = ?")
                        .param(v.aftersaleNo())
                        .query(BigDecimal.class)
                        .single())
                .isEqualByComparingTo("21.20");
        assertThat(jdbc.sql("SELECT refunded_quantity FROM order_item WHERE item_id = ?")
                        .param(a)
                        .query(BigDecimal.class)
                        .single())
                .isEqualByComparingTo("1");
        assertThat(events.of(AftersaleRefunded.class)).anySatisfy(e -> {
            assertThat(e.aftersaleNo()).isEqualTo(v.aftersaleNo());
            assertThat(e.shippedBeforeRefund()).isFalse();
            assertThat(e.items())
                    .singleElement()
                    .satisfies(i -> assertThat(i.splits()).hasSize(2));
        });
        // 退款成功的单不能再撤销；买家视图不含内部日志
        AftersaleDetailView d = buyer.detail(user, v.aftersaleNo());
        assertThat(d.summary().status()).isEqualTo(AftersaleStatus.REFUNDED);
        // 买家时间线只留写给买家的正文：自己的说明保留，系统记录（金额、政策命中码）不给（变更 iteration-5 #740）
        assertThat(d.timeline()).anySatisfy(l -> {
            assertThat(l.action()).isEqualTo(com.yuanyuan.aftersale.api.AftersaleAction.APPLY);
            assertThat(l.content()).isEqualTo("oops");
        });
        assertThat(d.timeline())
                .filteredOn(l -> l.actorType() == com.yuanyuan.aftersale.api.ActorType.SYSTEM)
                .filteredOn(l -> l.action() != com.yuanyuan.aftersale.api.AftersaleAction.RETURN_LABEL_FAILED
                        && l.action() != com.yuanyuan.aftersale.api.AftersaleAction.RETURN_EXCEPTION)
                .allSatisfy(l -> assertThat(l.content()).isNull());
        assertThat(seller.detail(1L, v.aftersaleNo()).timeline()).anySatisfy(l -> {
            assertThat(l.action()).isEqualTo(com.yuanyuan.aftersale.api.AftersaleAction.REFUND_REQUESTED);
            assertThat(l.content()).isNotNull();
        });
        // 已退完、无进行中的售后（变更 iteration-5 #743）
        assertThat(query.orderProgress(o.orderNo())).isEmpty();
        assertThat(d.items())
                .singleElement()
                .satisfies(i -> assertThat(i.splits()).hasSize(2));
        assertThatThrownBy(
                        () -> buyer.cancel(new AftersaleBuyerApi.CancelAftersaleCommand(rid(), user, v.aftersaleNo())))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_STATE_INVALID");

        // 付款后取消（冷静期）：剩余行，其中 b 已出库 → 部分拦截失败，只退成功的行；BUYER_CANCEL 不建客服工单
        FULFILLMENT.interceptFail.add(b);
        publish(new OrderCancelRequested(
                DomainEvent.newEventId(),
                o.orderNo(),
                Instant.now(),
                o.orderNo(),
                o.parentOrderNo(),
                user,
                1L,
                List.of(a, b),
                "BUYER_CANCEL_IN_COOLING",
                "CR-1",
                "self.vsmall.2c"));
        String cancel = await().atMost(Duration.ofSeconds(20))
                .until(
                        () -> jdbc.sql(
                                        "SELECT aftersale_no FROM aftersale_order WHERE order_no = ? AND system_trigger ="
                                                + " 'BUYER_CANCEL_IN_COOLING'")
                                .param(o.orderNo())
                                .query(String.class)
                                .optional()
                                .orElse(null),
                        x -> x != null);
        awaitStatus(cancel, AftersaleStatus.REFUNDING);
        assertThat(refundTotal(cancel)).isEqualByComparingTo("21.20"); // 只退 a 剩余的 1 件，b 已出库移出；运费不退
        assertThat(jdbc.sql("SELECT COUNT(*) FROM aftersale_item WHERE aftersale_no = ?")
                        .param(cancel)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        refundSucceeds(cancel);
        FULFILLMENT.interceptFail.clear();
        // 拦截失败移出的 b 回到未售后（不再“售后中”，签收后可退货，cn-#69）
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(itemAftersale(o.orderNo(), b)).isEqualTo("NONE"));

        // 重复的取消请求（同一请求号）不再建单
        publish(new OrderCancelRequested(
                DomainEvent.newEventId(),
                o.orderNo(),
                Instant.now(),
                o.orderNo(),
                o.parentOrderNo(),
                user,
                1L,
                List.of(a, b),
                "BUYER_CANCEL_IN_COOLING",
                "CR-1",
                "self.vsmall.2c"));

        // 客服代取消剩余的 b：全部失败 → 关闭 INTERCEPT_FAILED（OPS 发起转客服待办）；交易上的取消请求号随之清掉（cn-#69）
        jdbc.sql("UPDATE trade_order SET cancel_request_no = 'CR-2' WHERE order_no = ?")
                .param(o.orderNo())
                .update();
        FULFILLMENT.interceptFail.add(b);
        publish(new OrderCancelRequested(
                DomainEvent.newEventId(),
                o.orderNo(),
                Instant.now(),
                o.orderNo(),
                o.parentOrderNo(),
                user,
                1L,
                List.of(b),
                "OPS_CANCEL",
                "CR-2",
                "self.vsmall.2c"));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(jdbc.sql("SELECT close_reason FROM aftersale_order WHERE order_no = ?"
                                        + " AND initiator = 'PLATFORM'")
                                .param(o.orderNo())
                                .query(String.class)
                                .list())
                        .containsExactly("INTERCEPT_FAILED"));
        FULFILLMENT.interceptFail.clear();
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(itemAftersale(o.orderNo(), b)).isEqualTo("NONE");
            assertThat(jdbc.sql("SELECT COUNT(*) FROM trade_order WHERE order_no = ? AND cancel_request_no IS NOT NULL")
                            .param(o.orderNo())
                            .query(Long.class)
                            .single())
                    .isZero();
        });
        assertThat(jdbc.sql("SELECT COUNT(*) FROM aftersale_item_lock WHERE item_id = ?")
                        .param(b)
                        .query(Long.class)
                        .single())
                .isZero();
    }

    private String itemAftersale(String orderNo, long itemId) {
        return jdbc.sql("SELECT aftersale_status FROM order_item WHERE order_no = ? AND item_id = ?")
                .param(orderNo)
                .param(itemId)
                .query(String.class)
                .single();
    }

    @Test
    @Order(2)
    void coolingCancelOfWholeOrderRefundsFreightAndClosesTheOrder() {
        long user = nextUser();
        long a = nextItem();
        long g = nextItem();
        Seeded o = seed(
                user,
                "WAIT_SHIP",
                null,
                null,
                "6.99",
                new Line(a, "GOODS", 1, "30.00", "1.80"),
                new Line(g, "GIFT", 1, "4.00", "0"));
        publish(new OrderCancelRequested(
                DomainEvent.newEventId(),
                o.orderNo(),
                Instant.now(),
                o.orderNo(),
                o.parentOrderNo(),
                user,
                1L,
                List.of(a, g),
                "BUYER_CANCEL_IN_COOLING",
                "CR-X",
                "self.vsmall.2c"));
        String no = aftersaleOfOrder(o.orderNo());
        awaitStatus(no, AftersaleStatus.REFUNDING);
        assertThat(refundTotal(no)).isEqualByComparingTo("38.79"); // 31.80 + 运费 6.99 全退
        assertThat(PAYMENT.refunds.get(no)).isEqualTo(Money.usd("38.79"));
        refundSucceeds(no);
        // 交易：交付前全部退完 → 子单关闭（ALL_REFUNDED），赠品行一并退回
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            Map<String, Object> t = jdbc.sql(
                            "SELECT status, close_reason, refund_status FROM trade_order WHERE order_no = ?")
                    .param(o.orderNo())
                    .query()
                    .singleRow();
            assertThat(t.get("status")).isEqualTo("CLOSED");
            assertThat(t.get("close_reason")).isEqualTo("ALL_REFUNDED");
            assertThat(t.get("refund_status")).isEqualTo("FULL");
        });
        assertThat(events.of(OrderClosed.class)).anySatisfy(e -> {
            assertThat(e.bizNo()).isEqualTo(o.orderNo());
            assertThat(e.wasPaid()).isTrue();
        });
        assertThat(jdbc.sql("SELECT COUNT(*) FROM order_refund_detail WHERE biz_no = ? AND item_id = 0")
                        .param(no)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        assertThat(stock.restored.stream().filter(r -> r.aftersaleNo().equals(no)))
                .hasSize(2);
    }

    @Test
    @Order(3)
    void pendingInterceptWaitsForTheEventAndTimesOutToCustomerService() throws Exception {
        long user = nextUser();
        long a = nextItem();
        Seeded o = seed(user, "WAIT_SHIP", null, null, "0", new Line(a, "GOODS", 1, "15.00", "0"));
        FULFILLMENT.pendingIntercept = true;
        try {
            AftersaleView v = seller.initiateRefund(new AftersaleSellerApi.SellerInitiateRefundCommand(
                    rid(), 1L, 99L, o.orderNo(), List.of(item(a, 1)), "OUT_OF_STOCK", "no stock"));
            assertThat(v.status()).isEqualTo(AftersaleStatus.INTERCEPTING);
            // 3PL 回执：失败 → 关闭并转客服（卖家发起）
            publish(new InterceptResult(
                    DomainEvent.newEventId(),
                    v.aftersaleNo(),
                    Instant.now(),
                    o.orderNo(),
                    v.aftersaleNo(),
                    List.of(new InterceptLineOutcome(a, Quantity.ONE, Quantity.ZERO, false, "OUTBOUND")),
                    "self.vsmall.2c"));
            awaitStatus(v.aftersaleNo(), AftersaleStatus.CLOSED);
            assertThat(openedCases()).anySatisfy(c -> {
                assertThat(c.sourceType()).isEqualTo("INTERCEPT_FAILED");
                assertThat(c.aftersaleNo()).isEqualTo(v.aftersaleNo());
            });
            // 再次拦截一直没有回执：超时 2 小时转人工（不迁移状态）
            AftersaleView v2 = seller.initiateRefund(new AftersaleSellerApi.SellerInitiateRefundCommand(
                    rid(), 1L, 99L, o.orderNo(), List.of(item(a, 1)), null, null));
            expire(v2.aftersaleNo());
            runJob("timeout");
            assertThat(status(v2.aftersaleNo())).isEqualTo("INTERCEPTING");
            assertThat(row(v2.aftersaleNo()).get("node_deadline_at")).isNull();
            assertThat(row(v2.aftersaleNo()).get("case_no")).isNotNull();
            // 迟到的成功回执照常推进
            publish(new InterceptResult(
                    DomainEvent.newEventId(),
                    v2.aftersaleNo(),
                    Instant.now(),
                    o.orderNo(),
                    v2.aftersaleNo(),
                    List.of(new InterceptLineOutcome(a, Quantity.ONE, Quantity.ONE, true, null)),
                    "self.vsmall.2c"));
            awaitStatus(v2.aftersaleNo(), AftersaleStatus.REFUNDING);
            refundSucceeds(v2.aftersaleNo());
            // 没有可退的行
            assertThatThrownBy(() -> seller.initiateRefund(new AftersaleSellerApi.SellerInitiateRefundCommand(
                            rid(), 1L, 99L, o.orderNo(), List.of(item(a, 1)), null, null)))
                    .hasFieldOrPropertyWithValue("code", "AFTERSALE_NOT_ELIGIBLE");
            assertThatThrownBy(() -> seller.initiateRefund(new AftersaleSellerApi.SellerInitiateRefundCommand(
                            rid(), 2L, 99L, o.orderNo(), List.of(item(a, 1)), null, null)))
                    .hasFieldOrPropertyWithValue("code", "AFTERSALE_ORDER_NOT_FOUND");
        } finally {
            FULFILLMENT.pendingIntercept = false;
        }
    }

    /** 2026-11-28 staging 走查 FC-1（高）：卖家缺货退款填 2 件行里的 1 件，曾按整行退 2 件的钱、库存回补 2 件。 */
    @Test
    @Order(4)
    void sellerOutOfStockRefundOfPartOfALineRefundsOnlyThatQuantity() throws Exception {
        long user = nextUser();
        long a = nextItem();
        Seeded o = seed(user, "WAIT_SHIP", null, null, "0", new Line(a, "GOODS", 2, "40.00", "0"));
        AftersaleView v = seller.initiateRefund(new AftersaleSellerApi.SellerInitiateRefundCommand(
                rid(), 1L, 99L, o.orderNo(), List.of(item(a, 1)), "OUT_OF_STOCK", null));
        awaitStatus(v.aftersaleNo(), AftersaleStatus.REFUNDING);
        Map<String, Object> line = jdbc.sql("SELECT quantity, line_quantity, line_pay_amount FROM aftersale_item"
                        + " WHERE aftersale_no = ? AND item_id = ?")
                .param(v.aftersaleNo())
                .param(a)
                .query()
                .singleRow();
        assertThat((BigDecimal) line.get("quantity")).isEqualByComparingTo("1");
        assertThat((BigDecimal) line.get("line_quantity")).isEqualByComparingTo("2");
        BigDecimal half = ((BigDecimal) line.get("line_pay_amount")).divide(BigDecimal.valueOf(2));
        assertThat(refundTotal(v.aftersaleNo())).isEqualByComparingTo(half);
        assertThat(PAYMENT.refunds.get(v.aftersaleNo())).isEqualTo(Money.usd(half.toPlainString()));
        refundSucceeds(v.aftersaleNo());
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(stock.restored.stream()
                                .filter(r -> r.aftersaleNo().equals(v.aftersaleNo()))
                                .map(r -> r.quantity().value())
                                .reduce(BigDecimal.ZERO, BigDecimal::add))
                        .isEqualByComparingTo("1"));
        // 超过剩余件数拒绝（不按整行退）；剩下的 1 件仍可退
        assertThatThrownBy(() -> seller.initiateRefund(new AftersaleSellerApi.SellerInitiateRefundCommand(
                        rid(), 1L, 99L, o.orderNo(), List.of(item(a, 2)), "OUT_OF_STOCK", null)))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_QUANTITY_EXCEEDED");
        AftersaleView rest = seller.initiateRefund(new AftersaleSellerApi.SellerInitiateRefundCommand(
                rid(), 1L, 99L, o.orderNo(), List.of(item(a, 1)), "OUT_OF_STOCK", null));
        awaitStatus(rest.aftersaleNo(), AftersaleStatus.REFUNDING);
        assertThat(refundTotal(rest.aftersaleNo())).isEqualByComparingTo(half);
    }

    /** 钱货互锁（专题 10 §2“先锁货再退钱”）：拦截未出结果不退钱、拦截失败不退钱、部分成功只退成功的行。 */
    @Test
    @Order(4)
    void noRefundIsSentBeforeGoodsAreLockedByInterception() throws Exception {
        long user = nextUser();
        long a = nextItem();
        long b = nextItem();
        Seeded o = seed(
                user,
                "WAIT_SHIP",
                null,
                null,
                "0",
                new Line(a, "GOODS", 1, "10.00", "0"),
                new Line(b, "GOODS", 1, "20.00", "0"));
        FULFILLMENT.pendingIntercept = true;
        try {
            AftersaleView pending = seller.initiateRefund(new AftersaleSellerApi.SellerInitiateRefundCommand(
                    rid(), 1L, 99L, o.orderNo(), List.of(item(a, 1), item(b, 1)), "OUT_OF_STOCK", null));
            assertThat(pending.status()).isEqualTo(AftersaleStatus.INTERCEPTING);
            runJob("compensate"); // 补偿任务也不能在锁货前发出退款
            assertThat(PAYMENT.refunds).doesNotContainKey(pending.aftersaleNo());
            assertThat(row(pending.aftersaleNo()).get("refund_no")).isNull();
            assertThat(jdbc.sql("SELECT COUNT(*) FROM aftersale_refund_split WHERE aftersale_no = ?")
                            .param(pending.aftersaleNo())
                            .query(Long.class)
                            .single())
                    .isZero();
            // 全部拦截失败（已出库）：关闭，不退钱
            publish(new InterceptResult(
                    DomainEvent.newEventId(),
                    pending.aftersaleNo(),
                    Instant.now(),
                    o.orderNo(),
                    pending.aftersaleNo(),
                    List.of(
                            new InterceptLineOutcome(a, Quantity.ONE, Quantity.ZERO, false, "OUTBOUND"),
                            new InterceptLineOutcome(b, Quantity.ONE, Quantity.ZERO, false, "OUTBOUND")),
                    "self.vsmall.2c"));
            awaitStatus(pending.aftersaleNo(), AftersaleStatus.CLOSED);
            runJob("compensate");
            assertThat(PAYMENT.refunds).doesNotContainKey(pending.aftersaleNo());
        } finally {
            FULFILLMENT.pendingIntercept = false;
        }
        // 部分成功：只对拦截成功的行退款，金额只含成功行
        FULFILLMENT.interceptFail.add(b);
        try {
            AftersaleView partial = seller.initiateRefund(new AftersaleSellerApi.SellerInitiateRefundCommand(
                    rid(), 1L, 99L, o.orderNo(), List.of(item(a, 1), item(b, 1)), "OUT_OF_STOCK", null));
            assertThat(partial.status()).isEqualTo(AftersaleStatus.REFUNDING);
            await().atMost(Duration.ofSeconds(20))
                    .untilAsserted(() -> assertThat(PAYMENT.refunds.get(partial.aftersaleNo()))
                            .isEqualTo(Money.usd("10.00")));
            assertThat(jdbc.sql("SELECT COUNT(*) FROM aftersale_item_lock WHERE item_id = ?")
                            .param(b)
                            .query(Long.class)
                            .single())
                    .isZero();
        } finally {
            FULFILLMENT.interceptFail.clear();
        }
    }

    // ================================================================ 2. 退货退款

    @Test
    @Order(10)
    void policyReturnWithPrepaidLabelRefundsOnFirstScanAndRestocksOnInspection() {
        long user = nextUser();
        long a = nextItem();
        Seeded o = seed(user, "SHIPPED", daysAgo(6), daysAgo(3), "8.00", new Line(a, "GOODS", 2, "50.00", "6.00"));
        AftersaleBuyerApi.EligibilityView ev =
                buyer.checkEligibility(new AftersaleBuyerApi.EligibilityQuery(user, o.orderNo(), a));
        assertThat(ev.allowedTypes())
                .containsExactly(AftersaleType.RETURN_REFUND, AftersaleType.REFUND_ONLY_SHIPPED, AftersaleType.RESHIP);
        assertThat(ev.returnMethods()).contains(ReturnMethod.PREPAID_LABEL, ReturnMethod.QR_CODE);
        assertThat(ev.policyIn()).isTrue();
        assertThat(ev.deadline()).isAfter(Instant.now());

        AftersaleView v = buyer.apply(new AftersaleBuyerApi.ApplyAftersaleCommand(
                rid(),
                user,
                o.orderNo(),
                AftersaleType.RETURN_REFUND,
                List.of(item(a, 1)),
                List.of(),
                "NO_LONGER_NEEDED",
                null,
                List.of(),
                ReturnMethod.PREPAID_LABEL));
        assertThat(v.status()).isEqualTo(AftersaleStatus.WAIT_BUYER_RETURN);
        // 预付面单在提交后生成，买家责任：面单费从退款扣
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() ->
                        assertThat(buyer.getReturnLabel(user, v.aftersaleNo())).isNotNull());
        assertThat(buyer.getReturnLabel(user, v.aftersaleNo()).fee()).isEqualTo(Money.usd("6.50"));
        assertThat(row(v.aftersaleNo()).get("return_label_fee")).isEqualTo(new BigDecimal("6.50"));
        assertThat(buyer.detail(user, v.aftersaleNo()).actions()).contains("DOWNLOAD_LABEL", "SUBMIT_RETURN", "CANCEL");

        // 承运商首扫：风险低、金额不超过阈值 → 首扫即退（53.00 − 6.50）
        publish(new ReturnShipmentScanned(
                DomainEvent.newEventId(),
                v.aftersaleNo(),
                Instant.now(),
                v.aftersaleNo(),
                "USPS",
                "9400",
                Instant.now(),
                "self.vsmall.2c"));
        awaitStatus(v.aftersaleNo(), AftersaleStatus.REFUNDING);
        assertThat(refundTotal(v.aftersaleNo())).isEqualByComparingTo("46.50");
        assertThat(row(v.aftersaleNo()).get("refund_on_scan")).isIn(true, 1, (byte) 1);
        refundSucceeds(v.aftersaleNo());
        assertThat(stock.restored.stream().filter(r -> r.aftersaleNo().equals(v.aftersaleNo())))
                .isEmpty();

        // 到仓签收后补验收：回补可售
        publish(new ReturnShipmentSigned(
                DomainEvent.newEventId(),
                v.aftersaleNo(),
                Instant.now(),
                v.aftersaleNo(),
                "PKR",
                Instant.now(),
                "08817",
                null,
                "self.vsmall.2c"));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(seller.detail(1L, v.aftersaleNo())
                                .returnShipment()
                                .signedAt())
                        .isNotNull());
        assertThat(seller.list(
                                1L,
                                new AftersaleListQuery(
                                        List.of(),
                                        null,
                                        AftersaleQueue.WAIT_INSPECT,
                                        o.orderNo(),
                                        null,
                                        null,
                                        null,
                                        new PageQuery(1, 20)))
                        .items())
                .extracting(s -> s.aftersaleNo())
                .contains(v.aftersaleNo());
        seller.inspect(new AftersaleSellerApi.InspectCommand(
                rid(),
                1L,
                7L,
                v.aftersaleNo(),
                InspectResult.RESELLABLE,
                "ok",
                List.of(),
                List.of(a),
                Map.of(),
                Map.of(a, Money.usd("1.00"))));
        assertThat(stock.restored).anySatisfy(r -> {
            assertThat(r.aftersaleNo()).isEqualTo(v.aftersaleNo());
            assertThat(r.resellable()).isTrue();
            assertThat(r.warehouseId()).isEqualTo(77L);
        });
        assertThat(seller.detail(1L, v.aftersaleNo()).actions()).doesNotContain("INSPECT");

        // 第二件：自寄 + 质量问题（卖家责任不扣面单费）→ 签收地不一致风控 → 验收调低 → 退款失败 → 重试
        AftersaleView v2 = buyer.apply(new AftersaleBuyerApi.ApplyAftersaleCommand(
                rid(),
                user,
                o.orderNo(),
                AftersaleType.RETURN_REFUND,
                List.of(item(a, 1)),
                List.of(),
                "DEFECTIVE",
                "broken",
                List.of("aftersale/x.jpg"),
                ReturnMethod.BUYER_SELF));
        assertThat(v2.status()).isEqualTo(AftersaleStatus.WAIT_BUYER_RETURN);
        assertThat(buyer.getReturnLabel(user, v2.aftersaleNo())).isNull();
        assertThatThrownBy(() -> buyer.submitReturnShipment(new AftersaleBuyerApi.SubmitReturnShipmentCommand(
                        rid(),
                        user,
                        v2.aftersaleNo(),
                        "USPS",
                        "9400" + Math.abs(v.aftersaleNo().hashCode()))))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_TRACKING_INVALID"); // 运单号已被另一张单用过
        assertThatThrownBy(() -> buyer.submitReturnShipment(
                        new AftersaleBuyerApi.SubmitReturnShipmentCommand(rid(), user, v2.aftersaleNo(), "USPS", " ")))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_TRACKING_INVALID");
        AftersaleView shipped = buyer.submitReturnShipment(
                new AftersaleBuyerApi.SubmitReturnShipmentCommand(rid(), user, v2.aftersaleNo(), "UPS", "1Z999"));
        assertThat(shipped.status()).isEqualTo(AftersaleStatus.WAIT_SELLER_RECEIVE);
        assertThat(buyer.submitReturnShipment(new AftersaleBuyerApi.SubmitReturnShipmentCommand(
                                rid(), user, v2.aftersaleNo(), "UPS", "1Z999"))
                        .status())
                .isEqualTo(AftersaleStatus.WAIT_SELLER_RECEIVE); // 幂等
        await().atMost(Duration.ofSeconds(10)).until(() -> FULFILLMENT.count("trackReturn") > 0);
        publish(new ReturnShipmentSigned(
                DomainEvent.newEventId(),
                v2.aftersaleNo(),
                Instant.now(),
                v2.aftersaleNo(),
                "PK2",
                Instant.now(),
                "10001",
                "DEST_MISMATCH",
                "self.vsmall.2c"));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(
                        () -> assertThat(row(v2.aftersaleNo()).get("risk_flag")).isEqualTo("DEST_MISMATCH"));
        assertThat(row(v2.aftersaleNo()).get("sub_node")).isEqualTo("RECEIVED");
        assertThatThrownBy(() -> seller.inspect(new AftersaleSellerApi.InspectCommand(
                        rid(),
                        1L,
                        7L,
                        v2.aftersaleNo(),
                        InspectResult.DEFECTIVE,
                        null,
                        List.of(),
                        List.of(),
                        Map.of(),
                        Map.of(a, Money.usd("99.00")))))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_AMOUNT_EXCEEDED");
        PAYMENT.rejectNext = true;
        seller.inspect(new AftersaleSellerApi.InspectCommand(
                rid(),
                1L,
                7L,
                v2.aftersaleNo(),
                InspectResult.DEFECTIVE,
                "scratched",
                List.of("aftersale/y.jpg"),
                List.of(),
                Map.of(),
                Map.of(a, Money.usd("40.00"))));
        assertThat(refundTotal(v2.aftersaleNo())).isEqualByComparingTo("40.00");
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() ->
                        assertThat(row(v2.aftersaleNo()).get("refund_status")).isEqualTo("FAILED"));
        // 退款失败待重试：买家订单显示“退款处理中”（E25，变更 iteration-5 #743）
        assertThat(query.orderProgress((String) row(v2.aftersaleNo()).get("order_no")))
                .contains(com.yuanyuan.aftersale.api.OrderAftersaleProgress.REFUND_IN_PROGRESS);
        assertThat(seller.list(
                                1L,
                                new AftersaleListQuery(
                                        List.of(),
                                        null,
                                        AftersaleQueue.REFUND_FAILED,
                                        null,
                                        null,
                                        null,
                                        null,
                                        new PageQuery(1, 50)))
                        .items())
                .extracting(s -> s.aftersaleNo())
                .contains(v2.aftersaleNo());
        // 未发出的退款：人工重试重新发出
        admin.retryRefund(v2.aftersaleNo(), 5L);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(
                        () -> assertThat(row(v2.aftersaleNo()).get("refund_no")).isNotNull());
        // 渠道失败 → 永久失败转线下 → 重试转调支付
        Map<String, Object> r = row(v2.aftersaleNo());
        publish(new RefundFailed(
                DomainEvent.newEventId(),
                v2.aftersaleNo(),
                Instant.now(),
                (String) r.get("refund_no"),
                "AFTERSALE",
                (String) r.get("pay_no"),
                (String) r.get("parent_order_no"),
                Money.usd("40.00"),
                "expired_or_canceled_card",
                true,
                "self.vsmall.2c"));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() ->
                        assertThat(row(v2.aftersaleNo()).get("refund_status")).isEqualTo("OFFLINE_PENDING"));
        assertThat(query.orderProgress((String) row(v2.aftersaleNo()).get("order_no")))
                .contains(com.yuanyuan.aftersale.api.OrderAftersaleProgress.REFUND_IN_PROGRESS);
        // 支付拒绝重试（变更 iteration-4 #194）：调支付在售后单行锁外，拒绝时恢复重试前的 refund_status 并照旧同步报错；
        // 像管理后台控制器一样包在外层事务里（与审计同事务），占位用独立事务，恢复时不会等外层持有的行锁
        PAYMENT.rejectRetryNext = true;
        long started = System.nanoTime();
        assertThatThrownBy(() -> tx.executeWithoutResult(st -> admin.retryRefund(v2.aftersaleNo(), 5L)))
                .hasFieldOrPropertyWithValue("code", "PAY_REFUND_ON_HOLD");
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(10));
        assertThat(row(v2.aftersaleNo()).get("refund_status")).isEqualTo("OFFLINE_PENDING");
        assertThat(admin.retryRefund(v2.aftersaleNo(), 5L).status()).isEqualTo(AftersaleStatus.REFUNDING);
        assertThat(row(v2.aftersaleNo()).get("refund_status")).isEqualTo("PROCESSING");
        assertThat(PAYMENT.calls.stream().anyMatch(c -> c.method().equals("retryRefund")))
                .isTrue();
        admin.retryRefund(v2.aftersaleNo(), 5L); // 处理中：幂等
        refundSucceeds(v2.aftersaleNo());
        assertThat(stock.restored).anySatisfy(x -> {
            assertThat(x.aftersaleNo()).isEqualTo(v2.aftersaleNo());
            assertThat(x.resellable()).isFalse(); // 残次
        });
        // 退完：不能再申请
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(
                                buyer.checkEligibility(new AftersaleBuyerApi.EligibilityQuery(user, o.orderNo(), a))
                                        .notAllowedReason())
                        .isEqualTo("This item has already been refunded."));
        assertThatThrownBy(() -> admin.retryRefund(v2.aftersaleNo(), 5L))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_STATE_INVALID");
    }

    /**
     * 退货面单在售后单行锁之外购买（变更 iteration-4 #193）：购买期间买家撤销不会被行锁挡住；
     * 撤销时还没有面单，关闭流程不作废，回写阶段发现单已关闭，自行作废刚买的面单。
     */
    @Test
    @Order(13)
    void labelBoughtWhileTheBuyerCancelsIsVoidedWithoutBlockingTheCancel() {
        long user = nextUser();
        long a = nextItem();
        Seeded o = seed(user, "SHIPPED", daysAgo(6), daysAgo(3), "0", new Line(a, "GOODS", 2, "60.00", "0"));
        java.util.concurrent.atomic.AtomicReference<AftersaleStatus> cancelled =
                new java.util.concurrent.atomic.AtomicReference<>();
        FULFILLMENT.onCreateLabel = no -> {
            FULFILLMENT.onCreateLabel = x -> {};
            // 另一个请求线程撤销：旧实现在买面单时持有售后单行锁，这里会等锁直到超时
            Thread t = new Thread(
                    () -> cancelled.set(buyer.cancel(new AftersaleBuyerApi.CancelAftersaleCommand(rid(), user, no))
                            .status()));
            t.start();
            try {
                t.join(15_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        long voids = FULFILLMENT.count("voidReturnLabel");
        AftersaleView v = buyer.apply(new AftersaleBuyerApi.ApplyAftersaleCommand(
                rid(),
                user,
                o.orderNo(),
                AftersaleType.RETURN_REFUND,
                List.of(item(a, 1)),
                List.of(),
                "ORDERED_BY_MISTAKE",
                null,
                List.of(),
                ReturnMethod.PREPAID_LABEL));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(cancelled.get()).isEqualTo(AftersaleStatus.CLOSED));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(
                        () -> assertThat(FULFILLMENT.count("voidReturnLabel")).isEqualTo(voids + 1));
        Map<String, Object> shipment = jdbc.sql(
                        "SELECT label_url, label_voided FROM return_shipment WHERE aftersale_no = ?")
                .param(v.aftersaleNo())
                .query()
                .singleRow();
        assertThat(shipment.get("label_url")).isNull();
        assertThat(((Number) shipment.get("label_voided")).intValue()).isEqualTo(1);
    }

    /**
     * 面单购买占位（变更 iteration-4 #240）：首次购买失败后买家两个标签页同时查看面单，只有抢到占位的一次调履约买面单，
     * 另一次直接返回“生成中”（null）；占位租约未过期时不重复购买，过期（进程在购买中退出）后可被新请求接管。
     */
    @Test
    @Order(48)
    void concurrentLabelRequestsBuyTheLabelOnlyOnce() throws Exception {
        long user = nextUser();
        long a = nextItem();
        Seeded o = seed(user, "SHIPPED", daysAgo(6), daysAgo(3), "0", new Line(a, "GOODS", 2, "60.00", "0"));
        long before = FULFILLMENT.count("createReturnLabel");
        FULFILLMENT.onCreateLabel = no -> {
            throw new IllegalStateException("simulated label purchase failure");
        };
        AftersaleView v;
        try {
            v = buyer.apply(new AftersaleBuyerApi.ApplyAftersaleCommand(
                    rid(),
                    user,
                    o.orderNo(),
                    AftersaleType.RETURN_REFUND,
                    List.of(item(a, 1)),
                    List.of(),
                    "NO_LONGER_NEEDED",
                    null,
                    List.of(),
                    ReturnMethod.PREPAID_LABEL));
            await().atMost(Duration.ofSeconds(20))
                    .untilAsserted(() ->
                            assertThat(FULFILLMENT.count("createReturnLabel")).isEqualTo(before + 1));
        } finally {
            FULFILLMENT.onCreateLabel = x -> {};
        }
        String no = v.aftersaleNo();
        // 失败释放占位：可以再买
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(
                                jdbc.sql("SELECT label_claim_token FROM return_shipment WHERE aftersale_no = ?")
                                        .param(no)
                                        .query()
                                        .singleRow()
                                        .get("label_claim_token"))
                        .isNull());

        java.util.concurrent.atomic.AtomicInteger entered = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        FULFILLMENT.onCreateLabel = x -> {
            if (!no.equals(x)) {
                return;
            }
            entered.incrementAndGet();
            try {
                release.await(5, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        long mid = labelCalls(no);
        java.util.concurrent.atomic.AtomicReference<ReturnLabelView> first =
                new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicReference<ReturnLabelView> second =
                new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicBoolean secondDone = new java.util.concurrent.atomic.AtomicBoolean();
        try {
            Thread t1 = new Thread(() -> first.set(buyer.getReturnLabel(user, no)));
            t1.start();
            await().atMost(Duration.ofSeconds(10)).until(() -> entered.get() == 1);
            Thread t2 = new Thread(() -> {
                second.set(buyer.getReturnLabel(user, no));
                secondDone.set(true);
            });
            t2.start();
            t2.join(10_000);
            assertThat(secondDone.get())
                    .as("second request returns without waiting")
                    .isTrue();
            assertThat(second.get()).as("label still being generated").isNull();
            release.countDown();
            t1.join(10_000);
        } finally {
            release.countDown();
            FULFILLMENT.onCreateLabel = x -> {};
        }
        assertThat(entered.get()).isEqualTo(1);
        assertThat(labelCalls(no)).isEqualTo(mid + 1);
        assertThat(first.get()).isNotNull();
        Map<String, Object> shipment = jdbc.sql(
                        "SELECT label_url, label_claim_token, label_claim_until FROM return_shipment WHERE aftersale_no = ?")
                .param(no)
                .query()
                .singleRow();
        assertThat(shipment.get("label_url")).isNotNull();
        assertThat(shipment.get("label_claim_token")).isNull();
        assertThat(shipment.get("label_claim_until")).isNull();

        // 租约：未过期的占位挡住新的购买；过期后被接管（履约 / 渠道按幂等键先查是否已买到）
        jdbc.sql("UPDATE return_shipment SET label_url = NULL, label_claim_token = 'stale',"
                        + " label_claim_until = ? WHERE aftersale_no = ?")
                .params(LocalDateTime.now(ZoneOffset.UTC).plusMinutes(5), no)
                .update();
        long held = labelCalls(no);
        assertThat(buyer.getReturnLabel(user, no)).isNull();
        assertThat(labelCalls(no)).isEqualTo(held);
        jdbc.sql("UPDATE return_shipment SET label_claim_until = ? WHERE aftersale_no = ?")
                .params(LocalDateTime.now(ZoneOffset.UTC).minusMinutes(1), no)
                .update();
        assertThat(buyer.getReturnLabel(user, no)).isNotNull();
        assertThat(labelCalls(no)).isEqualTo(held + 1);
    }

    /**
     * 首扫即退退不了不回滚首扫（变更 iteration-5 #827）：售后单被争议冻结时首扫事件到达，“退货在途”照常落库，
     * 退款放弃（不置 refund_on_scan、不进退款中），到仓验收后再退；事件不再因退款被拒而反复补投。
     */
    @Test
    @Order(54)
    void firstScanStillMovesToInTransitWhenTheFastRefundIsRefused() throws Exception {
        long user = nextUser();
        long a = nextItem();
        Seeded o = seed(user, "SHIPPED", daysAgo(6), daysAgo(3), "0", new Line(a, "GOODS", 2, "50.00", "0"));
        AftersaleView v = buyer.apply(new AftersaleBuyerApi.ApplyAftersaleCommand(
                rid(),
                user,
                o.orderNo(),
                AftersaleType.RETURN_REFUND,
                List.of(item(a, 1)),
                List.of(),
                "NO_LONGER_NEEDED",
                null,
                List.of(),
                ReturnMethod.PREPAID_LABEL));
        String no = v.aftersaleNo();
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(buyer.getReturnLabel(user, no)).isNotNull());
        jdbc.sql("UPDATE aftersale_order SET dispute_hold = 1 WHERE aftersale_no = ?")
                .param(no)
                .update();
        publish(new ReturnShipmentScanned(
                DomainEvent.newEventId(), no, Instant.now(), no, "USPS", "9400", Instant.now(), "self.vsmall.2c"));
        awaitStatus(no, AftersaleStatus.WAIT_SELLER_RECEIVE);
        assertThat(row(no).get("refund_on_scan")).isIn(null, false, 0, (byte) 0);
        assertThat(row(no).get("refund_no")).isNull();
    }

    /**
     * 人工重试退款卡在处理中（变更 iteration-4 #241）：占位（PROCESSING）后、调支付前进程退出，aftersale.compensate 扫描超时的记录，
     * 按支付侧退款单推进——没重开（仍失败且完成时间早于占位）的按原退款单补发重试；重开后又失败的置失败等人工；已成功的推进到退款成功。
     */
    @Test
    @Order(49)
    void stuckRefundRetryIsReconciledByTheCompensationJob() throws Exception {
        long user = nextUser();
        long a = nextItem();
        Seeded o = seed(user, "SHIPPED", daysAgo(6), daysAgo(3), "0", new Line(a, "GOODS", 2, "50.00", "0"));
        AftersaleView v = buyer.apply(new AftersaleBuyerApi.ApplyAftersaleCommand(
                rid(),
                user,
                o.orderNo(),
                AftersaleType.RETURN_REFUND,
                List.of(item(a, 1)),
                List.of(),
                "NO_LONGER_NEEDED",
                null,
                List.of(),
                ReturnMethod.PREPAID_LABEL));
        String no = v.aftersaleNo();
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(buyer.getReturnLabel(user, no)).isNotNull());
        publish(new ReturnShipmentScanned(
                DomainEvent.newEventId(), no, Instant.now(), no, "USPS", "9400", Instant.now(), "self.vsmall.2c"));
        awaitStatus(no, AftersaleStatus.REFUNDING);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(row(no).get("refund_no")).isNotNull());
        String refundNo = (String) row(no).get("refund_no");
        Map<String, Object> r = row(no);
        publish(new RefundFailed(
                DomainEvent.newEventId(),
                no,
                Instant.now(),
                refundNo,
                "AFTERSALE",
                (String) r.get("pay_no"),
                (String) r.get("parent_order_no"),
                Money.usd((BigDecimal) r.get("refund_total")),
                "card_declined",
                false,
                "self.vsmall.2c"));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(row(no).get("refund_status")).isEqualTo("FAILED"));
        Instant failedAt = Instant.now().minus(Duration.ofHours(1));
        PAYMENT.refundStates.put(refundNo, paymentRefund(refundNo, no, RefundStatus.FAILED, 1, failedAt));

        // ① 占位后进程退出：停在 PROCESSING，支付侧没有重开
        PAYMENT.crashRetryNext = true;
        assertThatThrownBy(() -> admin.retryRefund(no, 5L)).isInstanceOf(Error.class);
        assertThat(row(no).get("refund_status")).isEqualTo("PROCESSING");
        long retries = retryCalls(refundNo);
        runJob("compensate");
        assertThat(retryCalls(refundNo)).as("not stuck long enough yet").isEqualTo(retries);
        ageRetry(no);
        runJob("compensate");
        assertThat(retryCalls(refundNo)).isEqualTo(retries + 1);
        assertThat(PAYMENT.refundStates.get(refundNo).status()).isEqualTo(RefundStatus.PROCESSING);
        assertThat(row(no).get("refund_status")).isEqualTo("PROCESSING");
        // 支付侧在途：补偿不再重复调用
        ageRetry(no);
        runJob("compensate");
        assertThat(retryCalls(refundNo)).isEqualTo(retries + 1);

        // ② 重开后又失败（RefundFailed 尚未送达）：置失败等人工，不自动再重试
        PAYMENT.refundStates.put(refundNo, paymentRefund(refundNo, no, RefundStatus.FAILED, 2, Instant.now()));
        ageRetry(no);
        runJob("compensate");
        assertThat(row(no).get("refund_status")).isEqualTo("FAILED");
        assertThat(retryCalls(refundNo)).isEqualTo(retries + 1);

        // ③ 再次人工重试后进程退出，而支付侧其实已成功（RefundSucceeded 尚未送达）：推进到退款成功
        PAYMENT.crashRetryNext = true;
        assertThatThrownBy(() -> admin.retryRefund(no, 5L)).isInstanceOf(Error.class);
        PAYMENT.refundStates.put(refundNo, paymentRefund(refundNo, no, RefundStatus.SUCCEEDED, 3, Instant.now()));
        ageRetry(no);
        runJob("compensate");
        awaitStatus(no, AftersaleStatus.REFUNDED);
        assertThat(row(no).get("refund_status")).isEqualTo("SUCCEEDED");
    }

    long labelCalls(String no) {
        return FULFILLMENT.calls.stream()
                .filter(c -> c.method().equals("createReturnLabel")
                        && no.equals(((FulfillmentApi.CreateReturnLabelCommand) c.args()[0]).aftersaleNo()))
                .count();
    }

    long retryCalls(String refundNo) {
        return PAYMENT.calls.stream()
                .filter(c -> c.method().equals("retryRefund") && refundNo.equals(c.args()[0]))
                .count();
    }

    void ageRetry(String no) {
        jdbc.sql("UPDATE aftersale_order SET refund_retry_at = ? WHERE aftersale_no = ?")
                .params(LocalDateTime.now(ZoneOffset.UTC).minusMinutes(30), no)
                .update();
    }

    static PaymentApi.RefundView paymentRefund(
            String refundNo, String no, RefundStatus status, int attempts, Instant finishedAt) {
        return new PaymentApi.RefundView(
                refundNo,
                com.yuanyuan.payment.api.RefundBizType.AFTERSALE,
                no,
                "TXN",
                Money.usd("50.00"),
                com.yuanyuan.payment.api.RefundMethod.ONLINE,
                status,
                attempts,
                status == RefundStatus.PROCESSING ? null : finishedAt);
    }

    /**
     * 退款率口径（迭代 3 #143 → 迭代 4 #122，参考亚马逊）：发货前取消不计入退款率，也不留在分母里。
     * 同一买家先在冷静期取消一笔大额订单，再下一单并退货：仍是 LOW、仍享首扫即退；发货后的退款照常计入。
     */
    @Test
    @Order(12)
    void cancellationBeforeShipmentDoesNotCountTowardsRefundRate() {
        long user = nextUser();
        long big = nextItem();
        Seeded cancelled = seed(user, "WAIT_SHIP", null, null, "0", new Line(big, "GOODS", 1, "300.00", "18.00"));
        paid(cancelled, "318.00");
        publish(new OrderCancelRequested(
                DomainEvent.newEventId(),
                cancelled.orderNo(),
                Instant.now(),
                cancelled.orderNo(),
                cancelled.parentOrderNo(),
                user,
                1L,
                List.of(big),
                "BUYER_CANCEL_IN_COOLING",
                "CR-" + big,
                "self.vsmall.2c"));
        String cancelNo = aftersaleOfOrder(cancelled.orderNo());
        awaitStatus(cancelNo, AftersaleStatus.REFUNDING);
        refundSucceeds(cancelNo);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(riskKind(cancelNo)).isEqualTo("CANCEL"));
        // 取消不进分子、并从分母扣除：没有任何发货后退款时退款率为 0
        assertThat(risk.refundRisk(user).level()).isEqualTo("LOW");
        assertThat(risk.refundRisk(user).refundRate()).isEqualByComparingTo("0");

        long a = nextItem();
        Seeded o = seed(user, "SHIPPED", daysAgo(6), daysAgo(3), "0", new Line(a, "GOODS", 1, "50.00", "6.00"));
        paid(o, "56.00");
        AftersaleView v = buyer.apply(new AftersaleBuyerApi.ApplyAftersaleCommand(
                rid(),
                user,
                o.orderNo(),
                AftersaleType.RETURN_REFUND,
                List.of(item(a, 1)),
                List.of(),
                "NO_LONGER_NEEDED",
                null,
                List.of(),
                ReturnMethod.PREPAID_LABEL));
        assertThat(v.status()).isEqualTo(AftersaleStatus.WAIT_BUYER_RETURN);
        publish(new ReturnShipmentScanned(
                DomainEvent.newEventId(),
                v.aftersaleNo(),
                Instant.now(),
                v.aftersaleNo(),
                "USPS",
                "9400" + a,
                Instant.now(),
                "self.vsmall.2c"));
        // 仍享首扫即退（旧口径下退款率 318 / 374 ≥ 0.3 → MEDIUM，不再首扫即退）
        awaitStatus(v.aftersaleNo(), AftersaleStatus.REFUNDING);
        assertThat(row(v.aftersaleNo()).get("refund_on_scan")).isIn(true, 1, (byte) 1);
        refundSucceeds(v.aftersaleNo());
        // 发货后的退款照常计入：分子 = 本次退款，分母 = 实付 374 − 取消 318 = 56
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(riskKind(v.aftersaleNo())).isEqualTo("REFUND"));
        BigDecimal refunded = refundTotal(v.aftersaleNo());
        assertThat(risk.refundRisk(user).refundRate())
                .isEqualByComparingTo(refunded.divide(new BigDecimal("56.00"), 4, java.math.RoundingMode.HALF_UP));
        assertThat(risk.refundRisk(user).level()).isEqualTo("MEDIUM");
    }

    /**
     * 风控分母：PAID 计数流水（正常由 OrderPaid 写入；本类的订单直接落库，发 OrderPaid 会让交易的履约启动监听读到不完整的快照，
     * 这里按 RefundRiskService.on(OrderPaid) 的写法直接写一条）。
     */
    void paid(Seeded o, String amount) {
        jdbc.sql("INSERT INTO refund_risk_event (id, user_id, kind, biz_no, amount, currency, occurred_at)"
                        + " VALUES (?, ?, 'PAID', ?, ?, 'USD', UTC_TIMESTAMP(3) - INTERVAL 10 DAY)")
                .params(IDS.incrementAndGet(), o.userId(), o.orderNo(), new BigDecimal(amount))
                .update();
    }

    String riskKind(String bizNo) {
        return jdbc.sql("SELECT kind FROM refund_risk_event WHERE biz_no = ? AND kind IN ('REFUND', 'CANCEL')")
                .param(bizNo)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    @Test
    @Order(11)
    void returnlessLowValueAndMismatchAndBuyerCancelVoidsLabel() {
        long user = nextUser();
        long cheap = nextItem();
        long pricey = nextItem();
        Seeded o = seed(
                user,
                "SHIPPED",
                daysAgo(6),
                daysAgo(3),
                "0",
                new Line(cheap, "GOODS", 1, "8.00", "0.48"),
                new Line(pricey, "GOODS", 3, "60.00", "0"));
        // 免退货：行实付不超过 $10 → 直接退款
        AftersaleView v = buyer.apply(new AftersaleBuyerApi.ApplyAftersaleCommand(
                rid(),
                user,
                o.orderNo(),
                AftersaleType.RETURN_REFUND,
                List.of(item(cheap, 1)),
                List.of(),
                "BETTER_PRICE",
                null,
                List.of(),
                null));
        assertThat(v.status()).isEqualTo(AftersaleStatus.REFUNDING);
        assertThat(row(v.aftersaleNo()).get("return_method")).isEqualTo("RETURNLESS");
        assertThat(refundTotal(v.aftersaleNo())).isEqualByComparingTo("8.48");
        refundSucceeds(v.aftersaleNo());

        // 撤销待寄回的单：作废已生成的面单
        AftersaleView c = buyer.apply(new AftersaleBuyerApi.ApplyAftersaleCommand(
                rid(),
                user,
                o.orderNo(),
                AftersaleType.RETURN_REFUND,
                List.of(item(pricey, 1)),
                List.of(),
                "ORDERED_BY_MISTAKE",
                null,
                List.of(),
                ReturnMethod.QR_CODE));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(seller.detail(1L, c.aftersaleNo())
                                .returnShipment()
                                .labelUrl())
                        .isNotNull());
        long voids = FULFILLMENT.count("voidReturnLabel");
        AftersaleView cancelled =
                buyer.cancel(new AftersaleBuyerApi.CancelAftersaleCommand(rid(), user, c.aftersaleNo()));
        assertThat(cancelled.status()).isEqualTo(AftersaleStatus.CLOSED);
        assertThat(FULFILLMENT.count("voidReturnLabel")).isEqualTo(voids + 1);
        assertThat(buyer.cancel(new AftersaleBuyerApi.CancelAftersaleCommand(rid(), user, c.aftersaleNo()))
                        .status())
                .isEqualTo(AftersaleStatus.CLOSED); // 幂等
        assertThatThrownBy(() ->
                        buyer.cancel(new AftersaleBuyerApi.CancelAftersaleCommand(rid(), user + 1, c.aftersaleNo())))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_NOT_FOUND");

        // 验收非原物：已拒绝、转客服、计入滥用记录
        AftersaleView m = buyer.apply(new AftersaleBuyerApi.ApplyAftersaleCommand(
                rid(),
                user,
                o.orderNo(),
                AftersaleType.RETURN_REFUND,
                List.of(item(pricey, 2)),
                List.of(),
                "NOT_AS_DESCRIBED",
                null,
                List.of("aftersale/z.jpg"),
                ReturnMethod.BUYER_SELF));
        buyer.submitReturnShipment(
                new AftersaleBuyerApi.SubmitReturnShipmentCommand(rid(), user, m.aftersaleNo(), "UPS", "1ZMISMATCH"));
        AftersaleView rejected = seller.inspect(new AftersaleSellerApi.InspectCommand(
                rid(),
                1L,
                7L,
                m.aftersaleNo(),
                InspectResult.MISMATCH,
                "empty box",
                List.of(),
                List.of(),
                Map.of(),
                null));
        assertThat(rejected.status()).isEqualTo(AftersaleStatus.REJECTED);
        assertThat(openedCases()).anySatisfy(x -> assertThat(x.aftersaleNo()).isEqualTo(m.aftersaleNo()));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(
                        () -> assertThat(risk.refundRisk(user).abuseListed()).isTrue());
        // 被拒后买家联系客服（返回工单号，状态不变；再次升级返回同一工单号）
        String caseNo =
                buyer.escalate(new AftersaleBuyerApi.EscalateCommand(rid(), user, m.aftersaleNo(), "I sent it"));
        assertThat(caseNo).isNotBlank();
        assertThat(buyer.escalate(new AftersaleBuyerApi.EscalateCommand(rid(), user, m.aftersaleNo(), "again")))
                .isEqualTo(caseNo);
        // 被拒 7 天未操作 → 超时关闭
        expire(m.aftersaleNo());
        assertThat(admin.replayTimeout(m.aftersaleNo(), 3L).status()).isEqualTo(AftersaleStatus.CLOSED);

        // 名单内：免退货与首扫即退都不适用，申请转客服审核；客服解除后恢复
        AftersaleView listed = buyer.apply(new AftersaleBuyerApi.ApplyAftersaleCommand(
                rid(),
                user,
                o.orderNo(),
                AftersaleType.RETURN_REFUND,
                List.of(item(pricey, 1)),
                List.of(),
                "NO_LONGER_NEEDED",
                null,
                List.of(),
                null));
        assertThat(listed.status()).isEqualTo(AftersaleStatus.WAIT_SELLER_AUDIT);
        riskAdmin.setRefundAbuse(new RiskAdminApi.SetRefundAbuseCommand(rid(), user, "CLEARED", "verified", 9L));
        assertThat(risk.refundRisk(user).abuseListed()).isFalse();
        assertThat(riskAdmin.refundRisk(user).level()).isIn("LOW", "MEDIUM");
        assertThatThrownBy(() ->
                        riskAdmin.setRefundAbuse(new RiskAdminApi.SetRefundAbuseCommand(rid(), user, "BAD", "x", 9L)))
                .isInstanceOf(BizException.class);
        riskAdmin.setRefundAbuse(new RiskAdminApi.SetRefundAbuseCommand(rid(), user, "LISTED", "manual", 9L));
        assertThat(risk.refundRisk(user).level()).isEqualTo("HIGH");
        riskAdmin.setRefundAbuse(new RiskAdminApi.SetRefundAbuseCommand(rid(), user, "CLEARED", "ok", 9L));
        // 客服同意：退货方式由客服确定
        AftersaleView approved = seller.approve(new AftersaleSellerApi.ApproveAftersaleCommand(
                rid(), 1L, 9L, listed.aftersaleNo(), null, null, ReturnMethod.PREPAID_LABEL, null, false));
        assertThat(approved.status()).isEqualTo(AftersaleStatus.WAIT_BUYER_RETURN);
        // 30 天未寄回 → 关闭并作废面单
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(seller.detail(1L, listed.aftersaleNo())
                                .returnShipment()
                                .labelUrl())
                        .isNotNull());
        expire(listed.aftersaleNo());
        assertThat(admin.replayTimeout(listed.aftersaleNo(), 3L).status()).isEqualTo(AftersaleStatus.CLOSED);
        assertThat(row(listed.aftersaleNo()).get("close_reason")).isEqualTo("TIMEOUT");
    }

    // ================================================================ 3. 政策外审核与四层上限

    @Test
    @Order(20)
    void outOfPolicyRefundIsReviewedWithPreviewRejectResubmitAndFreight() {
        long user = nextUser();
        long a = nextItem();
        Seeded o = seed(user, "COMPLETED", daysAgo(20), daysAgo(15), "5.00", new Line(a, "GOODS", 1, "30.00", "0"));
        // 缺凭证
        assertThatThrownBy(() -> buyer.apply(new AftersaleBuyerApi.ApplyAftersaleCommand(
                        rid(),
                        user,
                        o.orderNo(),
                        AftersaleType.REFUND_ONLY_SHIPPED,
                        List.of(item(a, 1)),
                        List.of(),
                        "DEFECTIVE",
                        null,
                        List.of(),
                        null)))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_EVIDENCE_REQUIRED");
        // 超过按件上限
        assertThatThrownBy(() -> buyer.apply(new AftersaleBuyerApi.ApplyAftersaleCommand(
                        rid(),
                        user,
                        o.orderNo(),
                        AftersaleType.REFUND_ONLY_SHIPPED,
                        List.of(new ItemApply(a, Quantity.of(1), Money.usd("30.01"))),
                        List.of(),
                        "DEFECTIVE",
                        null,
                        List.of("k.jpg"),
                        null)))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_AMOUNT_EXCEEDED");
        assertThatThrownBy(() -> buyer.apply(new AftersaleBuyerApi.ApplyAftersaleCommand(
                        rid(),
                        user,
                        o.orderNo(),
                        AftersaleType.REFUND_ONLY_SHIPPED,
                        List.of(item(a, 2)),
                        List.of(),
                        "DEFECTIVE",
                        null,
                        List.of("k.jpg"),
                        null)))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_QUANTITY_EXCEEDED");
        // 质量问题仅退款超过免退货阈值 → 政策外，客服审核
        AftersaleView v = buyer.apply(new AftersaleBuyerApi.ApplyAftersaleCommand(
                rid(),
                user,
                o.orderNo(),
                AftersaleType.REFUND_ONLY_SHIPPED,
                List.of(item(a, 1)),
                List.of(),
                "DEFECTIVE",
                "loose part",
                List.of("k.jpg"),
                null));
        assertThat(v.status()).isEqualTo(AftersaleStatus.WAIT_SELLER_AUDIT);
        assertThat(seller.list(
                                1L,
                                new AftersaleListQuery(
                                        List.of(),
                                        null,
                                        AftersaleQueue.POLICY_REVIEW,
                                        null,
                                        null,
                                        null,
                                        v.aftersaleNo(),
                                        new PageQuery(1, 20)))
                        .total())
                .isEqualTo(1L);

        AftersaleSellerApi.RefundPreviewView p = seller.previewRefund(new AftersaleSellerApi.RefundPreviewQuery(
                1L, v.aftersaleNo(), List.of(new ItemAmount(a, Money.usd("30.00"))), Money.usd("5.00")));
        assertThat(p.valid()).isTrue();
        assertThat(p.refundTotal()).isEqualTo(Money.usd("35.00"));
        assertThat(p.freightBalance()).isEqualTo(Money.usd("5.00"));
        AftersaleSellerApi.RefundPreviewView bad = seller.previewRefund(new AftersaleSellerApi.RefundPreviewQuery(
                1L, v.aftersaleNo(), List.of(new ItemAmount(a, Money.usd("31.00"))), Money.usd("6.00")));
        assertThat(bad.valid()).isFalse();
        assertThat(bad.lines().get(0).violation()).isEqualTo("EXCEEDS_LINE_BALANCE");
        assertThatThrownBy(() -> seller.approve(new AftersaleSellerApi.ApproveAftersaleCommand(
                        rid(),
                        1L,
                        9L,
                        v.aftersaleNo(),
                        List.of(new ItemAmount(a, Money.usd("31.00"))),
                        null,
                        null,
                        null,
                        false)))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_AMOUNT_EXCEEDED");
        assertThatThrownBy(() -> seller.approve(new AftersaleSellerApi.ApproveAftersaleCommand(
                        rid(), 1L, 9L, v.aftersaleNo(), null, Money.usd("5.01"), null, null, false)))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_FREIGHT_EXCEEDED");
        assertThatThrownBy(() -> seller.approve(new AftersaleSellerApi.ApproveAftersaleCommand(
                        rid(), 2L, 9L, v.aftersaleNo(), null, null, null, null, false)))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_NOT_FOUND");

        seller.negotiate(new AftersaleSellerApi.NegotiateCommand(
                rid(), 1L, 9L, v.aftersaleNo(), "Would $20 work?", Money.usd("20.00"), false));
        seller.negotiate(
                new AftersaleSellerApi.NegotiateCommand(rid(), 1L, 9L, v.aftersaleNo(), "internal", null, true));
        assertThat(buyer.detail(user, v.aftersaleNo()).timeline()).noneMatch(l -> "internal".equals(l.content()));
        assertThat(seller.detail(1L, v.aftersaleNo()).timeline()).anyMatch(l -> "internal".equals(l.content()));
        assertThatThrownBy(() -> seller.reject(
                        new AftersaleSellerApi.RejectAftersaleCommand(rid(), 1L, 9L, v.aftersaleNo(), " ", List.of())))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_REASON_INVALID");
        AftersaleView rej = seller.reject(new AftersaleSellerApi.RejectAftersaleCommand(
                rid(), 1L, 9L, v.aftersaleNo(), "Please send a photo of the defect", List.of("aftersale/r.jpg")));
        assertThat(rej.status()).isEqualTo(AftersaleStatus.REJECTED);
        // 买家修改重提（换成协商补偿 $20、0 件）
        AftersaleView re = buyer.modify(new AftersaleBuyerApi.ModifyAftersaleCommand(
                rid(),
                user,
                v.aftersaleNo(),
                List.of(new ItemApply(a, Quantity.ZERO, Money.usd("20.00"))),
                List.of(),
                "DEFECTIVE",
                "photo attached",
                List.of("aftersale/p.jpg")));
        assertThat(re.status()).isEqualTo(AftersaleStatus.WAIT_SELLER_AUDIT);
        assertThat(row(v.aftersaleNo()).get("resubmit_count")).isEqualTo(1);
        // 客服同意并追加退运费（取子单运费锁）
        AftersaleView ok = seller.approve(new AftersaleSellerApi.ApproveAftersaleCommand(
                rid(), 1L, 9L, v.aftersaleNo(), null, Money.usd("2.00"), null, null, false));
        assertThat(ok.status()).isEqualTo(AftersaleStatus.REFUNDING);
        assertThat(refundTotal(v.aftersaleNo())).isEqualByComparingTo("22.00");
        assertThat(row(v.aftersaleNo()).get("seller_borne_freight")).isEqualTo(new BigDecimal("2.00"));
        refundSucceeds(v.aftersaleNo());
        assertThat(jdbc.sql("SELECT COUNT(*) FROM aftersale_freight_lock WHERE order_no = ?")
                        .param(o.orderNo())
                        .query(Long.class)
                        .single())
                .isZero();
        // 协商补偿不改变已退件数：之后按件退货仍可申请，按件上限被行余额兜住（30 − 20 = 10 → 免退货）
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(
                                buyer.checkEligibility(new AftersaleBuyerApi.EligibilityQuery(user, o.orderNo(), a))
                                        .maxRefundable())
                        .isEqualTo(Money.usd("10.00")));
        AftersaleView rest = buyer.apply(new AftersaleBuyerApi.ApplyAftersaleCommand(
                rid(),
                user,
                o.orderNo(),
                AftersaleType.RETURN_REFUND,
                List.of(item(a, 1)),
                List.of(),
                "DEFECTIVE",
                null,
                List.of("p.jpg"),
                null));
        assertThat(rest.status()).isEqualTo(AftersaleStatus.REFUNDING);
        assertThat(refundTotal(rest.aftersaleNo())).isEqualByComparingTo("10.00");
        // 查询接口（客服侧栏聚合）
        assertThat(query.listByOrder(o.orderNo())).hasSize(2);
        assertThat(query.find(v.aftersaleNo()))
                .get()
                .satisfies(s -> assertThat(s.refundTotal()).isEqualTo(Money.usd("22.00")));
        assertThat(query.find("AS-none")).isEmpty();
        assertThat(buyer.list(
                                user,
                                new AftersaleListQuery(
                                        List.of(AftersaleStatus.REFUNDED),
                                        null,
                                        null,
                                        null,
                                        null,
                                        null,
                                        null,
                                        new PageQuery(1, 10)))
                        .total())
                .isEqualTo(1L);
    }

    // ================================================================ 4. 未收到货与丢件

    @Test
    @Order(30)
    void notReceivedAutoRefundsWithoutProofAndGoesToReviewWithProof() {
        long user = nextUser();
        long a = nextItem();
        Seeded unsigned = seed(user, "SHIPPED", daysAgo(9), null, "0", new Line(a, "GOODS", 1, "25.00", "0"));
        FULFILLMENT.packages = List.of();
        AftersaleView auto = buyer.reportNotReceived(new AftersaleBuyerApi.ReportNotReceivedCommand(
                rid(), user, unsigned.orderNo(), List.of(), false, "never came", List.of()));
        assertThat(auto.status()).isEqualTo(AftersaleStatus.REFUNDING);
        refundSucceeds(auto.aftersaleNo());

        long b = nextItem();
        Seeded signed = seed(user, "SHIPPED", daysAgo(5), daysAgo(3), "0", new Line(b, "GOODS", 1, "25.00", "0"));
        FULFILLMENT.packages = List.of(new FulfillmentApi.PackageView(
                "PK1",
                Direction.OUTBOUND,
                "D1",
                "USPS",
                "GA",
                "9400",
                PackageStatus.OUTBOUND,
                TrackStatus.DELIVERED,
                "Delivered",
                daysAgo(5),
                daysAgo(5),
                daysAgo(3),
                "80202",
                true,
                true,
                false,
                List.of(new FulfillmentApi.PackageItemView(b, Quantity.ONE))));
        AftersaleView review = buyer.reportNotReceived(new AftersaleBuyerApi.ReportNotReceivedCommand(
                rid(), user, signed.orderNo(), List.of(item(b, 1)), true, null, List.of()));
        assertThat(review.status()).isEqualTo(AftersaleStatus.WAIT_SELLER_AUDIT);
        assertThat(row(review.aftersaleNo()).get("sub_node")).isEqualTo("INR_REVIEW");
        assertThat(query.orderEntries(signed.orderNo()))
                .extracting(com.yuanyuan.trade.api.ActionView::code)
                .containsExactly("VIEW_RETURN:" + b);
        assertThat(openedCases()).anySatisfy(c -> {
            assertThat(c.sourceType()).isEqualTo("NOT_RECEIVED_REVIEW");
            assertThat(c.aftersaleNo()).isEqualTo(review.aftersaleNo());
        });
        assertThat(seller.list(
                                1L,
                                new AftersaleListQuery(
                                        List.of(),
                                        null,
                                        AftersaleQueue.NOT_RECEIVED_REVIEW,
                                        null,
                                        null,
                                        null,
                                        review.aftersaleNo(),
                                        new PageQuery(1, 20)))
                        .total())
                .isEqualTo(1L);
        // 24 小时未处理：告警升级，不自动同意
        expire(review.aftersaleNo());
        admin.replayTimeout(review.aftersaleNo(), 3L);
        assertThat(status(review.aftersaleNo())).isEqualTo("WAIT_SELLER_AUDIT");
        // 客服同意补发
        AftersaleView reship = seller.approve(new AftersaleSellerApi.ApproveAftersaleCommand(
                rid(), 1L, 9L, review.aftersaleNo(), null, null, null, null, false));
        assertThat(reship.status()).isEqualTo(AftersaleStatus.RESHIPPING);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(row(review.aftersaleNo()).get("reship_delivery_no"))
                        .isNotNull());
        publish(new ReshipDeliveryShipped(
                DomainEvent.newEventId(),
                review.aftersaleNo(),
                Instant.now(),
                review.aftersaleNo(),
                signed.orderNo(),
                user,
                "DLR1",
                List.of("9400R"),
                "self.vsmall.2c"));
        awaitStatus(review.aftersaleNo(), AftersaleStatus.RESHIPPED);
        assertThat(events.of(AftersaleReshipped.class))
                .anySatisfy(e -> assertThat(e.aftersaleNo()).isEqualTo(review.aftersaleNo()));

        // 签收不足 48 小时
        long c = nextItem();
        Seeded fresh = seed(
                user,
                "SHIPPED",
                daysAgo(2),
                Instant.now().minus(Duration.ofHours(5)),
                "0",
                new Line(c, "GOODS", 1, "25.00", "0"));
        assertThatThrownBy(() -> buyer.reportNotReceived(new AftersaleBuyerApi.ReportNotReceivedCommand(
                        rid(), user, fresh.orderNo(), List.of(item(c, 1)), false, null, List.of())))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_NOT_RECEIVED_TOO_EARLY");
        // 变更 iteration-5 #1048：不到时间不给“没收到包裹”；已退完的订单没有入口，再提交被拒，不会建 0 元售后单
        assertThat(query.orderEntries(fresh.orderNo()))
                .extracting(com.yuanyuan.trade.api.ActionView::code)
                .containsExactly("APPLY_RETURN:" + c);
        assertThat(query.orderEntries(unsigned.orderNo())).isEmpty();
        assertThatThrownBy(() -> buyer.reportNotReceived(new AftersaleBuyerApi.ReportNotReceivedCommand(
                        rid(), user, unsigned.orderNo(), List.of(), false, null, List.of())))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_NOT_ELIGIBLE");
        assertThatThrownBy(() -> buyer.reportNotReceived(new AftersaleBuyerApi.ReportNotReceivedCommand(
                        rid(), user, unsigned.orderNo(), List.of(item(a, 1)), true, null, List.of())))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_NOT_ELIGIBLE");
        // INR 计入退款风险（90 天 ≥ 2 次即列入名单）
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(
                        () -> assertThat(risk.refundRisk(user).inrCount90d()).isEqualTo(2));
        assertThat(risk.refundRisk(user).abuseListed()).isTrue();
    }

    @Test
    @Order(31)
    void packageLostLetsBuyerChooseAndDefaultsToRefund() throws Exception {
        long user = nextUser();
        long a = nextItem();
        long b = nextItem();
        Seeded o = seed(
                user,
                "SHIPPED",
                daysAgo(12),
                null,
                "0",
                new Line(a, "GOODS", 1, "40.00", "0"),
                new Line(b, "GOODS", 1, "20.00", "0"));
        publish(new PackageLost(
                DomainEvent.newEventId(),
                "PKL1",
                Instant.now(),
                o.orderNo(),
                user,
                "D1",
                "PKL1",
                List.of(new LineQuantity(a, Quantity.ONE)),
                daysAgo(8),
                "self.vsmall.2c"));
        String lost = aftersaleOfOrder(o.orderNo());
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(row(lost).get("sub_node")).isEqualTo("LOST_CHOICE"));
        // 变更 iteration-5 #321：截止时间写入后才发选择事件
        assertThat(jdbc.sql("SELECT node_deadline_at FROM aftersale_order WHERE aftersale_no = ?")
                        .param(lost)
                        .query(java.time.LocalDateTime.class)
                        .single())
                .isNotNull();
        assertThat(buyer.detail(user, lost).actions()).containsExactly("CHOOSE_RESOLUTION");
        // 买家选补发；补发时无货 → 转按件退款
        stock.shortage = true;
        try {
            buyer.reportNotReceived(new AftersaleBuyerApi.ReportNotReceivedCommand(
                    rid(), user, o.orderNo(), List.of(item(a, 1)), true, null, List.of()));
            awaitStatus(lost, AftersaleStatus.REFUNDING);
            assertThat(refundTotal(lost)).isEqualByComparingTo("40.00");
            assertThat(row(lost).get("type")).isEqualTo("RESHIP");
        } finally {
            stock.shortage = false;
        }
        refundSucceeds(lost);

        // 第二个丢件：3 天未选 → 超时任务默认退款
        publish(new PackageLost(
                DomainEvent.newEventId(),
                "PKL2",
                Instant.now(),
                o.orderNo(),
                user,
                "D2",
                "PKL2",
                List.of(new LineQuantity(b, Quantity.ONE)),
                daysAgo(8),
                "self.vsmall.2c"));
        await().atMost(Duration.ofSeconds(20))
                .until(() ->
                        jdbc.sql("SELECT COUNT(*) FROM aftersale_order WHERE order_no = ? AND sub_node = 'LOST_CHOICE'")
                                        .param(o.orderNo())
                                        .query(Long.class)
                                        .single()
                                == 1L);
        String second = aftersaleOfOrder(o.orderNo());
        expire(second);
        // 失败退避中的单（变更 iteration-5 #839）：没到重试时间扫描跳过；到时间后照常处理，成功后失败次数清零
        jdbc.sql("UPDATE aftersale_order SET timeout_fail_count = 2,"
                        + " timeout_retry_at = UTC_TIMESTAMP(3) + INTERVAL 1 HOUR WHERE aftersale_no = ?")
                .param(second)
                .update();
        String before = jdbc.sql("SELECT status FROM aftersale_order WHERE aftersale_no = ?")
                .param(second)
                .query(String.class)
                .single();
        runJob("timeout");
        assertThat(jdbc.sql("SELECT status FROM aftersale_order WHERE aftersale_no = ?")
                        .param(second)
                        .query(String.class)
                        .single())
                .isEqualTo(before);
        jdbc.sql(
                        "UPDATE aftersale_order SET timeout_retry_at = UTC_TIMESTAMP(3) - INTERVAL 1 MINUTE WHERE aftersale_no = ?")
                .param(second)
                .update();
        runJob("timeout");
        awaitStatus(second, AftersaleStatus.REFUNDING);
        assertThat(jdbc.sql(
                                "SELECT timeout_fail_count FROM aftersale_order WHERE aftersale_no = ? AND timeout_retry_at IS NULL")
                        .param(second)
                        .query(Integer.class)
                        .single())
                .isZero();
        // 包裹又找到了：已退款的转客服跟进
        publish(new PackageRecovered(
                DomainEvent.newEventId(),
                "PKL2",
                Instant.now(),
                o.orderNo(),
                "D2",
                "PKL2",
                "DELIVERED",
                Instant.now(),
                "self.vsmall.2c"));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(openedCases())
                        .anySatisfy(c -> assertThat(c.sourceType()).isEqualTo("PACKAGE_RECOVERED")));
        runJob("compensate");
    }

    @Test
    @Order(32)
    void returnToSenderRefundsGoodsAndTaxAndRestocksAtTheWarehouse() {
        long user = nextUser();
        long a = nextItem();
        Seeded o = seed(user, "SHIPPED", daysAgo(10), null, "7.00", new Line(a, "GOODS", 2, "15.00", "1.80"));
        publish(new PackageReturnedToSender(
                DomainEvent.newEventId(), "PKS", Instant.now(), o.orderNo(), user, "D1", "PKS", "self.vsmall.2c"));
        publish(new ReturnToSenderReceived(
                DomainEvent.newEventId(),
                "PKS",
                Instant.now(),
                o.orderNo(),
                "D1",
                "PKS",
                88L,
                List.of(new LineQuantity(a, Quantity.of(2))),
                "REFUSED",
                "self.vsmall.2c"));
        String no = aftersaleOfOrder(o.orderNo());
        awaitStatus(no, AftersaleStatus.REFUNDING);
        assertThat(refundTotal(no)).isEqualByComparingTo("31.80"); // 商品与税，运费不退
        refundSucceeds(no);
        assertThat(stock.restored).anySatisfy(r -> {
            assertThat(r.aftersaleNo()).isEqualTo(no);
            assertThat(r.warehouseId()).isEqualTo(88L);
        });
    }

    /**
     * 一期收尾切片 O（变更 iteration-4 #382）：退回发件人且原因是地址问题 → 不立即退款，停在 RTS_CHOICE 等买家 7 天内选择；
     * 选改地址重发：退回的货先按到仓回补、再按补发扣减，补发发货单带新地址（密文落库），金额 0；同一订单第二次地址原因退回直接退款；
     * 另一单 7 天未选 → 超时任务维持仅退款。
     */
    @Test
    @Order(33)
    void addressReturnToSenderOffersOneFreeRedeliveryWithinSevenDays() throws Exception {
        long user = nextUser();
        long a = nextItem();
        long b = nextItem();
        Seeded o = seed(
                user,
                "SHIPPED",
                daysAgo(10),
                null,
                "7.00",
                new Line(a, "GOODS", 1, "15.00", "1.20"),
                new Line(b, "GOODS", 1, "25.00", "2.00"));
        publish(new ReturnToSenderReceived(
                DomainEvent.newEventId(),
                "PKA1",
                Instant.now(),
                o.orderNo(),
                "D1",
                "PKA1",
                88L,
                List.of(new LineQuantity(a, Quantity.ONE)),
                "ADDRESS",
                "self.vsmall.2c"));
        String no = aftersaleOfOrder(o.orderNo());
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(row(no).get("sub_node")).isEqualTo("RTS_CHOICE"));
        assertThat(status(no)).isEqualTo("WAIT_SELLER_AUDIT");
        assertThat(buyer.detail(user, no).actions()).contains("CHOOSE_REDELIVERY");
        assertThat(((LocalDateTime) row(no).get("node_deadline_at")))
                .isAfter(LocalDateTime.now(ZoneOffset.UTC).plusDays(6));
        // 缺地址拒绝；别人的单 404
        assertThatThrownBy(() -> buyer.resolveReturnToSender(
                        new AftersaleBuyerApi.ResolveReturnToSenderCommand(rid(), user, no, true, null)))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> buyer.resolveReturnToSender(
                        new AftersaleBuyerApi.ResolveReturnToSenderCommand(rid(), user + 1, no, false, null)))
                .isInstanceOf(BizException.class);
        int restoredBefore = stock.restored.size();
        AftersaleBuyerApi.RedeliveryAddress to = new AftersaleBuyerApi.RedeliveryAddress(
                "Ann Buyer", "9 New St", null, "Austin", "TX", "78701", "US", "+15125550100");
        buyer.resolveReturnToSender(new AftersaleBuyerApi.ResolveReturnToSenderCommand(rid(), user, no, true, to));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(
                        () -> assertThat(row(no).get("reship_delivery_no")).isNotNull());
        assertThat(row(no).get("type")).isEqualTo("RESHIP");
        assertThat(row(no).get("reship_ship_to")).isNotNull();
        assertThat(new String((byte[]) row(no).get("reship_ship_to"), java.nio.charset.StandardCharsets.ISO_8859_1))
                .doesNotContain("New St");
        assertThat(stock.restored.subList(restoredBefore, stock.restored.size()))
                .anySatisfy(r -> {
                    assertThat(r.aftersaleNo()).isEqualTo(no);
                    assertThat(r.warehouseId()).isEqualTo(88L);
                    assertThat(r.resellable()).isTrue();
                });
        assertThat(stock.calls).anySatisfy(c -> {
            assertThat(c.method()).isEqualTo("deductForReship");
            assertThat(((StockApi.ReshipDeductCommand) c.args()[0]).aftersaleNo())
                    .isEqualTo(no);
        });
        assertThat(FULFILLMENT.calls).anySatisfy(c -> {
            assertThat(c.method()).isEqualTo("createReshipDelivery");
            FulfillmentApi.ReshipCommand cmd = (FulfillmentApi.ReshipCommand) c.args()[0];
            assertThat(cmd.aftersaleNo()).isEqualTo(no);
            assertThat(cmd.shipTo().zip()).isEqualTo("78701");
        });

        // 同一订单再次地址原因退回：免费重发只给一次，直接退款
        publish(new ReturnToSenderReceived(
                DomainEvent.newEventId(),
                "PKA2",
                Instant.now(),
                o.orderNo(),
                "D2",
                "PKA2",
                88L,
                List.of(new LineQuantity(b, Quantity.ONE)),
                "ADDRESS",
                "self.vsmall.2c"));
        await().atMost(Duration.ofSeconds(20))
                .until(() ->
                        jdbc.sql("SELECT COUNT(*) FROM aftersale_order WHERE order_no = ? AND status = 'REFUNDING'")
                                        .param(o.orderNo())
                                        .query(Long.class)
                                        .single()
                                == 1L);

        // 另一单：7 天未选 → 超时维持仅退款
        long user2 = nextUser();
        long c = nextItem();
        Seeded o2 = seed(user2, "SHIPPED", daysAgo(10), null, "0", new Line(c, "GOODS", 1, "30.00", "0"));
        publish(new ReturnToSenderReceived(
                DomainEvent.newEventId(),
                "PKA3",
                Instant.now(),
                o2.orderNo(),
                "D3",
                "PKA3",
                88L,
                List.of(new LineQuantity(c, Quantity.ONE)),
                "ADDRESS",
                "self.vsmall.2c"));
        String idle = aftersaleOfOrder(o2.orderNo());
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(row(idle).get("sub_node")).isEqualTo("RTS_CHOICE"));
        expire(idle);
        runJob("timeout");
        awaitStatus(idle, AftersaleStatus.REFUNDING);
        assertThat(refundTotal(idle)).isEqualByComparingTo("30.00");
    }

    // ================================================================ 5. 系统事件、赠品、超时、代客

    @Test
    @Order(40)
    void systemEventsCreateUnshippedRefundsAndFastTracks() {
        long user = nextUser();
        long a = nextItem();
        Seeded o = seed(user, "WAIT_SHIP", null, null, "0", new Line(a, "GOODS", 1, "12.00", "0"));
        publish(new ShipmentCancelRequired(
                DomainEvent.newEventId(),
                "D9",
                Instant.now(),
                o.orderNo(),
                user,
                "D9",
                List.of(new LineQuantity(a, Quantity.ONE)),
                "DELAY_NOT_CONSENTED",
                "self.vsmall.2c"));
        String no = aftersaleOfOrder(o.orderNo());
        awaitStatus(no, AftersaleStatus.REFUNDING);
        assertThat(row(no).get("system_trigger")).isEqualTo("SHIPMENT_DELAY");

        long b = nextItem();
        Seeded r = seed(user, "WAIT_SHIP", null, null, "0", new Line(b, "GOODS", 1, "12.00", "0"));
        publish(new OrderRecallRefundRequired(
                DomainEvent.newEventId(),
                r.orderNo(),
                Instant.now(),
                user,
                1L,
                List.of(b + 900),
                List.of(b),
                "RECALL",
                null,
                null,
                null,
                "self.vsmall.2c"));
        String recall = aftersaleOfOrder(r.orderNo());
        awaitStatus(recall, AftersaleStatus.REFUNDING);
        // 订单不存在：记录错误、不重试
        publish(new OrderRecallRefundRequired(
                DomainEvent.newEventId(),
                "O-none",
                Instant.now(),
                user,
                1L,
                List.of(),
                List.of(),
                "RECALL",
                null,
                null,
                null,
                "self.vsmall.2c"));

        // 免审资格：商家迟发 / 疑似虚假发货写入，发货 / 揽收撤销
        publish(new ShipmentDelayed(
                DomainEvent.newEventId(),
                "D9",
                Instant.now(),
                r.orderNo(),
                user,
                1L,
                "D9",
                Instant.now(),
                null,
                DeliveryBy.SELLER,
                "self.vsmall.2c"));
        publish(new TrackingNotActivated(
                DomainEvent.newEventId(),
                "D9",
                Instant.now(),
                r.orderNo(),
                user,
                1L,
                "D9",
                "SUSPECTED_FAKE",
                Instant.now(),
                "self.vsmall.2c"));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(jdbc.sql("SELECT COUNT(*) FROM aftersale_fast_track WHERE order_no = ?"
                                        + " AND revoked_at IS NULL")
                                .param(r.orderNo())
                                .query(Long.class)
                                .single())
                        .isEqualTo(2L));
        publish(new OrderShipped(
                DomainEvent.newEventId(),
                r.orderNo(),
                Instant.now(),
                r.orderNo(),
                r.parentOrderNo(),
                user,
                1L,
                List.of("D9"),
                Instant.now(),
                true,
                DeliveryBy.SELLER,
                "self.vsmall.2c"));
        publish(new ShipmentPickedUp(
                DomainEvent.newEventId(),
                "D9",
                Instant.now(),
                r.orderNo(),
                "D9",
                "PK",
                DeliveryBy.SELLER,
                Instant.now(),
                "self.vsmall.2c"));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(jdbc.sql("SELECT COUNT(*) FROM aftersale_fast_track WHERE order_no = ?"
                                        + " AND revoked_at IS NULL")
                                .param(r.orderNo())
                                .query(Long.class)
                                .single())
                        .isZero());
    }

    // ================================================================ 召回（迭代 5 切片 5C，变更 iteration-5 #66–#71）

    @Autowired
    com.yuanyuan.aftersale.api.AftersaleRecallApi recallClaims;

    @Autowired
    com.yuanyuan.trade.api.TradeRecallApi recallProgress;

    String recallLineStatus(String recallNo, long itemId) {
        return jdbc.sql("SELECT status FROM aftersale_recall_line WHERE recall_no = ? AND item_id = ?")
                .params(recallNo, itemId)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    void openRecall(String recallNo, String remedy, long... productIds) {
        List<Long> ps = new ArrayList<>();
        for (long p : productIds) {
            ps.add(p);
        }
        publish(new com.yuanyuan.events.product.ProductRecallOpened(
                DomainEvent.newEventId(),
                recallNo,
                Instant.now(),
                recallNo,
                ps,
                List.of(),
                remedy,
                "Acme heater recall",
                null,
                null));
    }

    @Autowired
    com.yuanyuan.notification.api.NotificationSendApi notifications;

    void publishBlocked(long productId, int version, String source) {
        publish(new com.yuanyuan.events.product.ProductChanged(
                DomainEvent.newEventId(),
                String.valueOf(productId),
                Instant.now(),
                productId,
                productId,
                com.yuanyuan.events.product.ProductChangeType.BLOCKED,
                version,
                source,
                null));
    }

    /**
     * 单纯封禁（变更 iteration-5 #181；设计 交易“消费的事件”、售后“系统售后”）：待支付的关单（PRODUCT_BLOCKED），待发货的未出库行建系统仅退款并拦截，
     * 处理时已出库的行转客服待办，已发货子单不动，不发召回通知；重投不重复；召回单发起的封禁（blockSource = RECALL）不按单纯封禁处理。
     */
    @Test
    @Order(47)
    void plainProductBlockClosesUnpaidOrdersAndRefundsUnshippedLines() {
        long user = nextUser();
        long a = nextItem();
        Seeded unshipped = seed(user, "WAIT_SHIP", null, null, "0", new Line(a, "GOODS", 1, "20.00", "0"));
        // 扫描时还是待发货、售后处理时已全部出库（trade_order.shipped_at 已写）：转客服待办，不退款
        long b = nextItem();
        long c = nextItem();
        Seeded raced = seed(
                user,
                "WAIT_SHIP",
                null,
                null,
                "0",
                new Line(b, "GOODS", 1, "11.00", "0"),
                new Line(c, "GOODS", 1, "12.00", "0"));
        jdbc.sql("UPDATE trade_order SET shipped_at = ? WHERE order_no = ?")
                .params(LocalDateTime.now(ZoneOffset.UTC).minusHours(2), raced.orderNo())
                .update();
        long d = nextItem();
        Seeded shipped = seed(user, "SHIPPED", daysAgo(3), daysAgo(1), "0", new Line(d, "GOODS", 1, "30.00", "0"));
        long f = nextItem();
        Seeded unpaid = seed(user, "WAIT_PAY", null, null, "0", new Line(f, "GOODS", 1, "15.00", "0"));
        jdbc.sql(
                        "UPDATE parent_order SET pay_status = 'UNPAID', paid_at = NULL, pay_deadline = ? WHERE parent_order_no = ?")
                .params(LocalDateTime.now(ZoneOffset.UTC).plusMinutes(10), unpaid.parentOrderNo())
                .update();
        // 不相关的产品
        long other = nextItem();
        Seeded untouched = seed(user, "WAIT_SHIP", null, null, "0", new Line(other, "GOODS", 1, "5.00", "0"));
        // 全部指向同一被封禁产品
        long blockedProduct = a + 500;
        jdbc.sql("UPDATE order_item SET product_id = ? WHERE item_id IN (?, ?, ?, ?, ?)")
                .params(blockedProduct, a, b, c, d, f)
                .update();

        publishBlocked(blockedProduct, 3, null);
        String key = "BLK" + blockedProduct + "-3";

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(aftersaleOfOrder(unshipped.orderNo())).isNotNull();
            assertThat(jdbc.sql(
                                    "SELECT COUNT(*) FROM cs_case WHERE source_type = 'PRODUCT_BLOCKED' AND source_no IN (?, ?)")
                            .params(raced.orderNo() + ":" + b, raced.orderNo() + ":" + c)
                            .query(Long.class)
                            .single())
                    .isEqualTo(2L);
        });
        assertThat(row(aftersaleOfOrder(unshipped.orderNo())).get("system_trigger"))
                .isEqualTo("PRODUCT_RECALL");
        assertThat(row(aftersaleOfOrder(unshipped.orderNo())).get("type")).isEqualTo("REFUND_ONLY_UNSHIPPED");
        // 已发货子单与不相关的单不动
        assertThat(jdbc.sql("SELECT COUNT(*) FROM aftersale_order WHERE order_no IN (?, ?)")
                        .params(shipped.orderNo(), untouched.orderNo())
                        .query(Long.class)
                        .single())
                .isZero();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM aftersale_order WHERE order_no = ?")
                        .param(raced.orderNo())
                        .query(Long.class)
                        .single())
                .isZero();
        // 待支付的关单
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(jdbc.sql("SELECT close_reason FROM trade_order WHERE order_no = ?")
                                .param(unpaid.orderNo())
                                .query(String.class)
                                .single())
                        .isEqualTo("PRODUCT_BLOCKED"));
        // 单纯封禁不发召回通知、不登记召回售后行
        assertThat(jdbc.sql("SELECT COUNT(*) FROM inbox_message WHERE recipient_id = ? AND link LIKE '/recalls/%'")
                        .param(user)
                        .query(Long.class)
                        .single())
                .isZero();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM aftersale_recall_line WHERE order_no = ?")
                        .param(unshipped.orderNo())
                        .query(Long.class)
                        .single())
                .isZero();
        assertThat(jdbc.sql("SELECT kind FROM recall_notice_task WHERE recall_no = ?")
                        .param(key)
                        .query(String.class)
                        .single())
                .isEqualTo("BLOCK");

        // 重投同一封禁：任务键相同，不重复建单
        publishBlocked(blockedProduct, 3, null);
        await().during(Duration.ofSeconds(2))
                .atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(jdbc.sql("SELECT COUNT(*) FROM aftersale_order WHERE order_no = ?")
                                .param(unshipped.orderNo())
                                .query(Long.class)
                                .single())
                        .isEqualTo(1L));

        // 召回单发起的封禁：不建任务（由 ProductRecallOpened 处理）
        long recallProduct = nextItem() + 500;
        publishBlocked(recallProduct, 1, com.yuanyuan.events.product.ProductChanged.SOURCE_RECALL);
        await().during(Duration.ofSeconds(1))
                .atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(jdbc.sql("SELECT COUNT(*) FROM recall_notice_task WHERE recall_no = ?")
                                .param("BLK" + recallProduct + "-1")
                                .query(Long.class)
                                .single())
                        .isZero());
    }

    /** 召回通知是事务类消息：营销退订（scope = MARKETING）照常发，硬退信 / 投诉（scope = ALL）抑制（变更 iteration-5 #71）。 */
    @Test
    @Order(46)
    void recallMailIgnoresMarketingUnsubscribeButHonoursHardBounce() {
        String unsubscribed = "recall.unsub." + nextItem() + "@example.test";
        String bounced = "recall.bounce." + nextItem() + "@example.test";
        jdbc.sql(
                        "INSERT INTO suppression_list (channel, address_hash, reason, scope, created_at) VALUES"
                                + " ('EMAIL', ?, 'MANUAL', 'MARKETING', UTC_TIMESTAMP(3)), ('EMAIL', ?, 'HARD_BOUNCE', 'ALL', UTC_TIMESTAMP(3))")
                .params(
                        com.yuanyuan.common.crypto.Hashes.emailHash(unsubscribed),
                        com.yuanyuan.common.crypto.Hashes.emailHash(bounced))
                .update();
        Map<String, String> v = Map.of(
                "orderNo",
                "O1",
                "recallNo",
                "RC1",
                "recallTitle",
                "Heater",
                "remedyText",
                "a full refund",
                "recallUrl",
                "x");
        for (String to : List.of(unsubscribed, bounced)) {
            try {
                notifications.sendNow(new com.yuanyuan.notification.api.NotificationSendApi.SendNowCommand(
                        "PRODUCT_RECALL:RCT:" + to, "PRODUCT_RECALL", "EMAIL", "BUYER", nextUser(), to, v));
            } catch (RuntimeException e) {
                // 测试环境没有邮件渠道时可能失败；这里只核对是否被抑制
            }
        }
        String sql =
                "SELECT status FROM notification_send_log WHERE template_code = 'PRODUCT_RECALL' AND address_hash = ?";
        assertThat(jdbc.sql(sql)
                        .param(com.yuanyuan.common.crypto.Hashes.emailHash(unsubscribed))
                        .query(String.class)
                        .single())
                .isNotEqualTo("SUPPRESSED");
        assertThat(jdbc.sql(sql)
                        .param(com.yuanyuan.common.crypto.Hashes.emailHash(bounced))
                        .query(String.class)
                        .single())
                .isEqualTo("SUPPRESSED");
    }

    /**
     * ProductRecallOpened（商品）→ 交易按 product_id 扫已付款订单行、按子单发 OrderRecallRefundRequired → 售后：未出库行系统退款（拦截），
     * 已出库行开放召回售后（过了质量期也可）→ 通知：站内信 PRODUCT_RECALL；买家领取 REFUND（免退货、自动同意退款）、补救方式不符与重复领取被拒；
     * 进度看板（触达、申请、完成）；REPLACE 建补发待审核、REPAIR 转客服工单。
     */
    @Test
    @Order(45)
    void productRecallReachesBuyersAndOpensReturnlessRecallRemedies() {
        long user = nextUser();
        long other = nextUser();
        long a = nextItem(); // 未出库
        long b = nextItem(); // 已出库、早已过质量期（200 天前签收）
        long c = nextItem(); // 另一买家，已出库
        long untouched = nextItem(); // 不在召回范围内
        Seeded unshipped = seed(user, "WAIT_SHIP", null, null, "0", new Line(a, "GOODS", 1, "20.00", "0"));
        Seeded old = seed(
                user,
                "COMPLETED",
                daysAgo(205),
                daysAgo(200),
                "0",
                new Line(b, "GOODS", 1, "40.00", "0"),
                new Line(untouched, "GOODS", 1, "5.00", "0"));
        Seeded others = seed(other, "SHIPPED", daysAgo(3), daysAgo(1), "0", new Line(c, "GOODS", 2, "15.00", "0"));
        // 待支付（召回开启时还没付款）：按 PRODUCT_BLOCKED 关单，不触达
        long f = nextItem();
        Seeded unpaid = seed(other, "WAIT_PAY", null, null, "0", new Line(f, "GOODS", 1, "15.00", "0"));
        jdbc.sql(
                        "UPDATE parent_order SET pay_status = 'UNPAID', paid_at = NULL, pay_deadline = ? WHERE parent_order_no = ?")
                .params(LocalDateTime.now(ZoneOffset.UTC).plusMinutes(10), unpaid.parentOrderNo())
                .update();
        long g = nextItem(); // 首轮之后才付款的订单（补扫补上）
        String recallNo = "RCTEST" + nextItem();
        // 产品：seed 的 product_id = itemId + 500
        openRecall(recallNo, "REFUND", a + 500, b + 500, c + 500, f + 500, g + 500);

        // 交易：三张子单各发一次触达（立即推进第一轮）
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(
                        () -> assertThat(recallProgress.progress(recallNo).notifiedOrders())
                                .isEqualTo(3));
        var progress = recallProgress.progress(recallNo);
        assertThat(progress.affectedLines()).isEqualTo(3);
        assertThat(progress.notifiedBuyers()).isEqualTo(2);
        assertThat(progress.status()).isEqualTo("NOTIFYING"); // 等补扫
        assertThat(progress.scanRound()).isEqualTo(1);
        assertThat(progress.closedUnpaidOrders()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT CONCAT(status, '/', close_reason) FROM trade_order WHERE order_no = ?")
                        .param(unpaid.orderNo())
                        .query(String.class)
                        .single())
                .isEqualTo("CLOSED/PRODUCT_BLOCKED");

        // 售后：未出库行系统退款（拦截），已出库行可领取；不在范围内的行没有记录
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(recallLineStatus(recallNo, b)).isEqualTo("ELIGIBLE"));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(recallLineStatus(recallNo, a)).isEqualTo("AUTO_REFUND"));
        assertThat(recallLineStatus(recallNo, untouched)).isNull();
        String auto = aftersaleOfOrder(unshipped.orderNo());
        awaitStatus(auto, AftersaleStatus.REFUNDING);
        assertThat(row(auto).get("system_trigger")).isEqualTo("PRODUCT_RECALL");
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(recallLineStatus(recallNo, c)).isEqualTo("ELIGIBLE"));

        // 通知：站内信 PRODUCT_RECALL（事务类；本测试的买家无邮箱账号，邮件跳过）
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(
                        () -> assertThat(jdbc.sql("SELECT COUNT(*) FROM notification_send_log WHERE template_code ="
                                                + " 'PRODUCT_RECALL' AND channel = 'INBOX' AND recipient_id IN (?, ?)")
                                        .params(user, other)
                                        .query(Long.class)
                                        .single())
                                .isEqualTo(3));

        // 买家看到自己的召回行：已出库的可领取，未出库的已自动退款
        var mine = recallClaims.listForBuyer(user, recallNo);
        assertThat(mine)
                .extracting(com.yuanyuan.aftersale.api.AftersaleRecallApi.RecallLineView::itemId)
                .containsExactlyInAnyOrder(a, b);
        assertThat(mine.stream()
                        .filter(l -> l.itemId() == b)
                        .findFirst()
                        .orElseThrow()
                        .claimable())
                .isTrue();
        assertThat(mine.stream()
                        .filter(l -> l.itemId() == a)
                        .findFirst()
                        .orElseThrow()
                        .aftersaleNo())
                .isEqualTo(auto);
        assertThat(recallClaims.listForBuyer(other, recallNo)).hasSize(1);

        // 补救方式不符被拒；别人的行 404
        assertThatThrownBy(
                        () -> recallClaims.claim(new com.yuanyuan.aftersale.api.AftersaleRecallApi.ClaimRecallCommand(
                                rid(), user, recallNo, b, "REPLACE")))
                .isInstanceOf(BizException.class)
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_NOT_ELIGIBLE");
        assertThatThrownBy(
                        () -> recallClaims.claim(new com.yuanyuan.aftersale.api.AftersaleRecallApi.ClaimRecallCommand(
                                rid(), other, recallNo, b, "REFUND")))
                .isInstanceOf(BizException.class)
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_NOT_FOUND");

        // 领取退款：过了质量期仍可、免退货、政策内自动同意 → 退款中；同一 requestId 重放返回同一单；再领被拒
        String requestId = rid();
        var claimed = recallClaims.claim(new com.yuanyuan.aftersale.api.AftersaleRecallApi.ClaimRecallCommand(
                requestId, user, recallNo, b, "refund"));
        assertThat(claimed.status()).isEqualTo(com.yuanyuan.aftersale.api.AftersaleRecallApi.RecallLineStatus.CLAIMED);
        assertThat(claimed.claimable()).isFalse();
        String refundNo = claimed.aftersaleNo();
        awaitStatus(refundNo, AftersaleStatus.REFUNDING);
        Map<String, Object> r = row(refundNo);
        assertThat(r.get("type")).isEqualTo("REFUND_ONLY_SHIPPED");
        assertThat(r.get("system_trigger")).isEqualTo("PRODUCT_RECALL");
        assertThat(r.get("initiator")).isEqualTo("BUYER");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM return_shipment WHERE aftersale_no = ?")
                        .param(refundNo)
                        .query(Long.class)
                        .single())
                .isZero();
        assertThat(recallClaims
                        .claim(new com.yuanyuan.aftersale.api.AftersaleRecallApi.ClaimRecallCommand(
                                requestId, user, recallNo, b, "REFUND"))
                        .aftersaleNo())
                .isEqualTo(refundNo);
        assertThatThrownBy(
                        () -> recallClaims.claim(new com.yuanyuan.aftersale.api.AftersaleRecallApi.ClaimRecallCommand(
                                rid(), user, recallNo, b, "REFUND")))
                .isInstanceOf(BizException.class)
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_NOT_ELIGIBLE");
        refundSucceeds(refundNo);

        // 看板：申请 1、完成 1；未出库 1；可领取 2（含已领取）
        var stats = recallClaims.stats(recallNo);
        assertThat(stats.lines()).isEqualTo(3);
        assertThat(stats.autoRefundLines()).isEqualTo(1);
        assertThat(stats.eligibleLines()).isEqualTo(2);
        assertThat(stats.claimedLines()).isEqualTo(1);
        assertThat(stats.completedLines()).isEqualTo(1);
        assertThat(stats.buyers()).isEqualTo(2);

        // 事件重投：交易按（召回单, 子单）只登记一次，推进一轮不重复发送
        assertThat(recallProgress.advance(recallNo).notifiedOrders()).isEqualTo(3);

        // 首轮之后付款成功的订单（首轮扫描时它还是待支付或尚未落单）：补扫到点后进入第 2 轮补上，第 2 轮发完即 DONE
        Seeded paidLater = seed(other, "WAIT_SHIP", null, null, "0", new Line(g, "GOODS", 1, "15.00", "0"));
        jdbc.sql("UPDATE recall_notice_task SET rescan_at = ? WHERE recall_no = ?")
                .params(LocalDateTime.now(ZoneOffset.UTC).minusMinutes(1), recallNo)
                .update();
        recallProgress.advance(recallNo); // NOTIFYING → SCANNING（第 2 轮）
        recallProgress.advance(recallNo); // 扫描 → 发送（无新单）
        var done = recallProgress.advance(recallNo);
        assertThat(done.status()).isEqualTo("DONE");
        assertThat(done.notifiedOrders()).isEqualTo(4);
        assertThat(done.scanRound()).isEqualTo(2);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(recallLineStatus(recallNo, g)).isEqualTo("AUTO_REFUND"));
        awaitStatus(aftersaleOfOrder(paidLater.orderNo()), AftersaleStatus.REFUNDING);

        // REPLACE：建补发，进待审核（运营安排换新件）
        long d = nextItem();
        Seeded replace = seed(user, "SHIPPED", daysAgo(4), daysAgo(2), "0", new Line(d, "GOODS", 1, "30.00", "0"));
        String replaceRecall = "RCTEST" + nextItem();
        openRecall(replaceRecall, "REPLACE", d + 500);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(
                        () -> assertThat(recallLineStatus(replaceRecall, d)).isEqualTo("ELIGIBLE"));
        var replaced = recallClaims.claim(new com.yuanyuan.aftersale.api.AftersaleRecallApi.ClaimRecallCommand(
                rid(), user, replaceRecall, d, "REPLACE"));
        assertThat(row(replaced.aftersaleNo()).get("type")).isEqualTo("RESHIP");
        // 补发申请金额为 0（买家站不显示“Refund $行金额”，BL-R09）
        assertThat((BigDecimal) row(replaced.aftersaleNo()).get("apply_amount")).isEqualByComparingTo("0");
        assertThat(status(replaced.aftersaleNo())).isEqualTo(AftersaleStatus.WAIT_SELLER_AUDIT.name());
        assertThat(aftersaleOfOrder(replace.orderNo())).isEqualTo(replaced.aftersaleNo());
        // 运营确认换新件后同意：走已有补发流程到 RESHIPPED，看板算完成（变更 iteration-5 #186，处理 #73⑦）
        AftersaleView approvedReship = seller.approve(new AftersaleSellerApi.ApproveAftersaleCommand(
                rid(), 1L, 9L, replaced.aftersaleNo(), null, null, null, null, false));
        assertThat(approvedReship.status()).isEqualTo(AftersaleStatus.RESHIPPING);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(row(replaced.aftersaleNo()).get("reship_delivery_no"))
                        .isNotNull());
        publish(new ReshipDeliveryShipped(
                DomainEvent.newEventId(),
                replaced.aftersaleNo(),
                Instant.now(),
                replaced.aftersaleNo(),
                replace.orderNo(),
                user,
                "DLRREPLACE",
                List.of("9400REPLACE"),
                "self.vsmall.2c"));
        awaitStatus(replaced.aftersaleNo(), AftersaleStatus.RESHIPPED);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(
                        () -> assertThat(recallClaims.stats(replaceRecall).completedLines())
                                .isEqualTo(1L));

        // REPAIR：转客服工单（来源 RECALL_REPAIR），不建售后单；算完成
        long e = nextItem();
        Seeded repair = seed(user, "SHIPPED", daysAgo(4), daysAgo(2), "0", new Line(e, "GOODS", 1, "30.00", "0"));
        String repairRecall = "RCTEST" + nextItem();
        openRecall(repairRecall, "REPAIR", e + 500);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(
                        () -> assertThat(recallLineStatus(repairRecall, e)).isEqualTo("ELIGIBLE"));
        var repaired = recallClaims.claim(new com.yuanyuan.aftersale.api.AftersaleRecallApi.ClaimRecallCommand(
                rid(), user, repairRecall, e, "REPAIR"));
        assertThat(repaired.caseNo()).isNotBlank();
        assertThat(repaired.aftersaleNo()).isNull();
        assertThat(jdbc.sql("SELECT source_type FROM cs_case WHERE case_no = ?")
                        .param(repaired.caseNo())
                        .query(String.class)
                        .single())
                .isEqualTo("RECALL_REPAIR");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM aftersale_order WHERE order_no = ?")
                        .param(repair.orderNo())
                        .query(Long.class)
                        .single())
                .isZero();
        assertThat(recallClaims.stats(repairRecall).completedLines()).isEqualTo(1);
    }

    @Test
    @Order(41)
    void giftMustBeReturnedOrDeducted() {
        long user = nextUser();
        long a = nextItem();
        long g = nextItem();
        Seeded o = seed(
                user,
                "SHIPPED",
                daysAgo(6),
                daysAgo(3),
                "0",
                new Line(a, "GOODS", 2, "40.00", "0"),
                new Line(g, "GIFT", 1, "12.00", "0"));
        PROMOTION.giftReturn =
                List.of(new PromotionCalcApi.GiftReturnItem("gk" + g, 31L, g + 900, Quantity.ONE, Money.usd("12.00")));
        try {
            AftersaleBuyerApi.EligibilityView ev =
                    buyer.checkEligibility(new AftersaleBuyerApi.EligibilityQuery(user, o.orderNo(), a));
            assertThat(ev.giftsToReturn())
                    .singleElement()
                    .satisfies(x -> assertThat(x.deductIfNotReturned()).isEqualTo(Money.usd("12.00")));
            assertThat(buyer.checkEligibility(new AftersaleBuyerApi.EligibilityQuery(user, o.orderNo(), g))
                            .notAllowedReason())
                    .isNotNull();
            assertThatThrownBy(() -> buyer.apply(new AftersaleBuyerApi.ApplyAftersaleCommand(
                            rid(),
                            user,
                            o.orderNo(),
                            AftersaleType.RETURN_REFUND,
                            List.of(item(a, 1)),
                            List.of(),
                            "NO_LONGER_NEEDED",
                            null,
                            List.of(),
                            ReturnMethod.BUYER_SELF)))
                    .hasFieldOrPropertyWithValue("code", "AFTERSALE_GIFT_CHOICE_REQUIRED");
            assertThatThrownBy(() -> buyer.apply(new AftersaleBuyerApi.ApplyAftersaleCommand(
                            rid(),
                            user,
                            o.orderNo(),
                            AftersaleType.RETURN_REFUND,
                            List.of(item(g, 1)),
                            List.of(),
                            "NO_LONGER_NEEDED",
                            null,
                            List.of(),
                            null)))
                    .hasFieldOrPropertyWithValue("code", "AFTERSALE_NOT_ELIGIBLE");
            AftersaleView v = buyer.apply(new AftersaleBuyerApi.ApplyAftersaleCommand(
                    rid(),
                    user,
                    o.orderNo(),
                    AftersaleType.RETURN_REFUND,
                    List.of(item(a, 1)),
                    List.of(new GiftChoice(g, GiftHandling.KEEP_DEDUCT)),
                    "NO_LONGER_NEEDED",
                    null,
                    List.of(),
                    ReturnMethod.BUYER_SELF));
            buyer.submitReturnShipment(
                    new AftersaleBuyerApi.SubmitReturnShipmentCommand(rid(), user, v.aftersaleNo(), "UPS", "1ZGIFT"));
            // 签收后 3 个工作日未验收 → 自动验收通过并退款（货按残次入库）
            publish(new ReturnShipmentSigned(
                    DomainEvent.newEventId(),
                    v.aftersaleNo(),
                    Instant.now(),
                    v.aftersaleNo(),
                    "PKG",
                    Instant.now(),
                    "08817",
                    null,
                    "self.vsmall.2c"));
            await().atMost(Duration.ofSeconds(20))
                    .untilAsserted(() ->
                            assertThat(row(v.aftersaleNo()).get("sub_node")).isEqualTo("RECEIVED"));
            expire(v.aftersaleNo());
            assertThat(admin.replayTimeout(v.aftersaleNo(), 3L).status()).isEqualTo(AftersaleStatus.REFUNDING);
            assertThat(refundTotal(v.aftersaleNo())).isEqualByComparingTo("28.00"); // 40 − 赠品 12
            assertThat(row(v.aftersaleNo()).get("gift_deduction_amount")).isEqualTo(new BigDecimal("12.00"));
            refundSucceeds(v.aftersaleNo());
            assertThat(events.of(AftersaleRefunded.class)).anySatisfy(e -> {
                assertThat(e.aftersaleNo()).isEqualTo(v.aftersaleNo());
                assertThat(e.gifts())
                        .singleElement()
                        .satisfies(x -> assertThat(x.result()).isEqualTo("DEDUCTED"));
                assertThat(e.giftDeduction()).isEqualTo(Money.usd("12.00"));
            });
        } finally {
            PROMOTION.giftReturn = List.of();
        }
    }

    @Test
    @Order(42)
    void customerServiceCreatesOnBehalfAndForcesRefundsAndConfiguresTimeouts() {
        long user = nextUser();
        long a = nextItem();
        long b = nextItem();
        Seeded o = seed(
                user,
                "SHIPPED",
                daysAgo(6),
                daysAgo(3),
                "0",
                new Line(a, "GOODS", 1, "70.00", "0"),
                new Line(b, "GOODS", 1, "70.00", "0"));
        AftersaleView plain = admin.createOnBehalf(new AftersaleAdminApi.PlatformAftersaleCommand(
                rid(),
                9L,
                o.orderNo(),
                AftersaleType.REFUND_ONLY_SHIPPED,
                List.of(item(a, 1)),
                "OTHER",
                "per call",
                "CS1",
                false));
        assertThat(plain.status()).isEqualTo(AftersaleStatus.WAIT_SELLER_AUDIT);
        assertThat(row(plain.aftersaleNo()).get("case_no")).isEqualTo("CS1");
        AftersaleView forced = admin.createOnBehalf(new AftersaleAdminApi.PlatformAftersaleCommand(
                rid(),
                9L,
                o.orderNo(),
                AftersaleType.REFUND_ONLY_SHIPPED,
                List.of(item(b, 1)),
                "OTHER",
                "supervisor",
                null,
                true));
        assertThat(forced.status()).isEqualTo(AftersaleStatus.REFUNDING);
        // 拒付中：暂停退款与超时
        PAYMENT.holdNext = true;
        AftersaleView held = seller.approve(new AftersaleSellerApi.ApproveAftersaleCommand(
                rid(), 1L, 9L, plain.aftersaleNo(), null, null, null, null, false));
        assertThat(held.status()).isEqualTo(AftersaleStatus.REFUNDING);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() ->
                        assertThat(row(plain.aftersaleNo()).get("dispute_hold")).isIn(true, 1, (byte) 1));
        assertThatThrownBy(() -> admin.retryRefund(plain.aftersaleNo(), 5L))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_DISPUTE_HOLD");
        // 拒付事件（迭代 4）：DisputeOpened 再次到达不重复暂停；DisputeClosed 解除并重新发起因拒付暂停未发出的退款
        String payNo = (String) row(plain.aftersaleNo()).get("pay_no");
        tx.executeWithoutResult(st -> publisher.publishEvent(new com.yuanyuan.events.payment.DisputeOpened(
                java.util.UUID.randomUUID().toString(),
                "DPAF1",
                java.time.Instant.now(),
                "DPAF1",
                payNo,
                null,
                "TXAF1",
                Money.usd("1.00"),
                "fraudulent",
                null,
                null,
                "self.vsmall.2c")));
        tx.executeWithoutResult(st -> publisher.publishEvent(new com.yuanyuan.events.payment.DisputeClosed(
                java.util.UUID.randomUUID().toString(),
                "DPAF1",
                java.time.Instant.now(),
                "DPAF1",
                payNo,
                null,
                "TXAF1",
                "WON",
                Money.usd("1.00"),
                "self.vsmall.2c")));
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(row(plain.aftersaleNo()).get("dispute_hold")).isIn(false, 0, (byte) 0);
            assertThat(row(plain.aftersaleNo()).get("refund_no")).isNotNull();
        });

        admin.updateTimeoutConfig(new AftersaleAdminApi.TimeoutConfigCommand(
                9L, AftersaleType.RESHIP, AftersaleStatus.WAIT_SELLER_AUDIT, 600, "TRANSFER_TO_CS"));
        assertThat(admin.listTimeoutConfigs()).anySatisfy(c -> {
            assertThat(c.type()).isEqualTo(AftersaleType.RESHIP);
            assertThat(c.timeoutMinutes()).isEqualTo(600);
        });
        assertThatThrownBy(() -> admin.updateTimeoutConfig(
                        new AftersaleAdminApi.TimeoutConfigCommand(9L, null, AftersaleStatus.REJECTED, 0, "CLOSE")))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> admin.updateTimeoutConfig(
                        new AftersaleAdminApi.TimeoutConfigCommand(9L, null, AftersaleStatus.REJECTED, 10, "EXPLODE")))
                .isInstanceOf(BizException.class);
    }
    /**
     * 强制退款双人复核（迭代 3 #96 → 迭代 4 #123）：同一订单强制退款累计（含本次）超过 $500 只登记待复核；发起人不能复核；
     * 另一名员工通过后才执行；驳回不执行；旧入口 createOnBehalf(force) 超过阈值直接拒绝；拆单不能绕过阈值。
     */
    @Test
    @Order(43)
    void forceRefundAboveThresholdNeedsASecondReviewer() {
        long user = nextUser();
        long c = nextItem();
        long d = nextItem();
        long e = nextItem();
        Seeded o = seed(
                user,
                "SHIPPED",
                daysAgo(6),
                daysAgo(3),
                "0",
                new Line(c, "GOODS", 1, "300.00", "0"),
                new Line(d, "GOODS", 1, "250.00", "0"),
                new Line(e, "GOODS", 1, "100.00", "0"));
        // 300：未超过阈值，直接执行并留 AUTO_APPROVED 记录
        AftersaleAdminApi.ForceRefundResult first = admin.requestForceRefund(force(o, c, rid(), 9L));
        assertThat(first.review().status()).isEqualTo("AUTO_APPROVED");
        assertThat(first.review().amount()).isEqualTo(Money.usd("300.00"));
        assertThat(first.aftersale().status()).isEqualTo(AftersaleStatus.REFUNDING);
        assertThat(first.review().aftersaleNo()).isEqualTo(first.aftersale().aftersaleNo());

        // 再 250：累计 550 > 500（拆单不能绕过）→ 待复核，不建售后单
        String rid = rid();
        AftersaleAdminApi.ForceRefundResult pending = admin.requestForceRefund(force(o, d, rid, 9L));
        assertThat(pending.review().status()).isEqualTo("PENDING");
        assertThat(pending.aftersale()).isNull();
        assertThat(pending.review().orderForcedTotal()).isEqualTo(Money.usd("300.00"));
        assertThat(pending.review().threshold()).isEqualTo(Money.usd("500.00"));
        assertThat(jdbc.sql("SELECT COUNT(*) FROM aftersale_item_lock WHERE item_id = ?")
                        .param(d)
                        .query(Long.class)
                        .single())
                .isZero();
        // 幂等：同一发起人 + requestId 返回同一条
        assertThat(admin.requestForceRefund(force(o, d, rid, 9L)).review().reviewNo())
                .isEqualTo(pending.review().reviewNo());
        // 旧入口超过阈值直接拒绝，不留记录
        assertThatThrownBy(() -> admin.createOnBehalf(force(o, d, rid(), 9L)))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_REVIEW_REQUIRED");
        assertThat(admin.listForceRefundReviews(null))
                .extracting(AftersaleAdminApi.ForceRefundReviewView::reviewNo)
                .contains(pending.review().reviewNo());
        // 发起人不能复核
        assertThatThrownBy(() -> admin.reviewForceRefund(new AftersaleAdminApi.ForceRefundReviewCommand(
                        pending.review().reviewNo(), 9L, true, "self")))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_SELF_REVIEW");
        // 另一人复核通过 → 以发起人的申请执行
        AftersaleAdminApi.ForceRefundResult approved = admin.reviewForceRefund(
                new AftersaleAdminApi.ForceRefundReviewCommand(pending.review().reviewNo(), 10L, true, "verified"));
        assertThat(approved.review().status()).isEqualTo("APPROVED");
        assertThat(approved.review().reviewedBy()).isEqualTo(10L);
        assertThat(approved.aftersale().status()).isEqualTo(AftersaleStatus.REFUNDING);
        assertThat(refundTotal(approved.aftersale().aftersaleNo())).isEqualByComparingTo("250.00");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM aftersale_log WHERE aftersale_no = ? AND actor_id = 10"
                                + " AND content LIKE 'Force refund second review approved%'")
                        .param(approved.aftersale().aftersaleNo())
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        // 已处理的不能再复核
        assertThatThrownBy(() -> admin.reviewForceRefund(new AftersaleAdminApi.ForceRefundReviewCommand(
                        pending.review().reviewNo(), 11L, false, "late")))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_STATE_INVALID");

        // 再 100：累计 650 → 待复核 → 驳回，不执行
        AftersaleAdminApi.ForceRefundResult third = admin.requestForceRefund(force(o, e, rid(), 9L));
        assertThat(third.review().status()).isEqualTo("PENDING");
        AftersaleAdminApi.ForceRefundResult rejected = admin.reviewForceRefund(
                new AftersaleAdminApi.ForceRefundReviewCommand(third.review().reviewNo(), 10L, false, "no basis"));
        assertThat(rejected.review().status()).isEqualTo("REJECTED");
        assertThat(rejected.review().reviewRemark()).isEqualTo("no basis");
        assertThat(rejected.aftersale()).isNull();
        assertThat(admin.listForceRefundReviews("REJECTED"))
                .extracting(AftersaleAdminApi.ForceRefundReviewView::reviewNo)
                .contains(third.review().reviewNo());
        assertThatThrownBy(() -> admin.listForceRefundReviews("BOGUS")).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> admin.reviewForceRefund(
                        new AftersaleAdminApi.ForceRefundReviewCommand("FR-NONE", 10L, true, null)))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_NOT_FOUND");
        assertThatThrownBy(() -> admin.requestForceRefund(new AftersaleAdminApi.PlatformAftersaleCommand(
                        rid(),
                        9L,
                        o.orderNo(),
                        AftersaleType.REFUND_ONLY_SHIPPED,
                        List.of(item(e, 1)),
                        "OTHER",
                        null,
                        null,
                        false)))
                .isInstanceOf(BizException.class);
    }

    static AftersaleAdminApi.PlatformAftersaleCommand force(Seeded o, long itemId, String requestId, long operator) {
        return new AftersaleAdminApi.PlatformAftersaleCommand(
                requestId,
                operator,
                o.orderNo(),
                AftersaleType.REFUND_ONLY_SHIPPED,
                List.of(item(itemId, 1)),
                "OTHER",
                "supervisor ruling",
                "CS-FR",
                true);
    }

    /**
     * 回归（review-reverse）：同一订单两个不同 requestId 的强制退款并发发起时，累计判定须按订单串行。
     * 修复前两边都读到“已执行 + 待复核 = 0”，300 与 250 各自不超过阈值，双双 AUTO_APPROVED，双人复核被绕过。
     */
    @Test
    @Order(45)
    void concurrentForceRefundsOnOneOrderCannotBypassTheReviewThreshold() throws Exception {
        long user = nextUser();
        long c = nextItem();
        long d = nextItem();
        Seeded o = seed(
                user,
                "SHIPPED",
                daysAgo(6),
                daysAgo(3),
                "0",
                new Line(c, "GOODS", 1, "300.00", "0"),
                new Line(d, "GOODS", 1, "250.00", "0"));
        java.util.concurrent.CountDownLatch firstDone = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch secondStarted = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicReference<AftersaleAdminApi.ForceRefundResult> second =
                new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicReference<Throwable> secondError =
                new java.util.concurrent.atomic.AtomicReference<>();
        Thread other = new Thread(() -> {
            try {
                firstDone.await();
                secondStarted.countDown();
                second.set(admin.requestForceRefund(force(o, d, rid(), 12L)));
            } catch (Throwable t) {
                secondError.set(t);
            }
        });
        other.start();
        // 第一笔在未提交的事务里完成判定与执行，期间第二笔开始；第一笔提交后第二笔才能继续
        AftersaleAdminApi.ForceRefundResult first = tx.execute(st -> {
            AftersaleAdminApi.ForceRefundResult r = admin.requestForceRefund(force(o, c, rid(), 9L));
            firstDone.countDown();
            try {
                secondStarted.await();
                Thread.sleep(800);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return r;
        });
        other.join(60_000);
        assertThat(secondError.get()).isNull();
        assertThat(first.review().status()).isEqualTo("AUTO_APPROVED");
        assertThat(second.get().review().status()).isEqualTo("PENDING");
        assertThat(second.get().review().orderForcedTotal()).isEqualTo(Money.usd("300.00"));
        assertThat(second.get().aftersale()).isNull();
    }

    /**
     * 回归（review-reverse）：订单已有锚点行时多笔强制退款同时到达，按订单串行不得死锁。
     * 若用“INSERT IGNORE + SELECT … FOR UPDATE”，撞键的 INSERT 各自持有共享锁再申请排他锁会互相等待，其中一笔被回滚（500）。
     */
    @Test
    @Order(47)
    void simultaneousForceRefundsOnAnOrderWithAnExistingAnchorDoNotDeadlock() throws Exception {
        long user = nextUser();
        long a = nextItem();
        long b = nextItem();
        long c = nextItem();
        long d = nextItem();
        Seeded o = seed(
                user,
                "SHIPPED",
                daysAgo(6),
                daysAgo(3),
                "0",
                new Line(a, "GOODS", 1, "50.00", "0"),
                new Line(b, "GOODS", 1, "50.00", "0"),
                new Line(c, "GOODS", 1, "50.00", "0"),
                new Line(d, "GOODS", 1, "50.00", "0"));
        assertThat(admin.requestForceRefund(force(o, a, rid(), 9L)).review().status())
                .isEqualTo("AUTO_APPROVED"); // 锚点行此时已存在
        long[] items = {b, c, d};
        java.util.concurrent.CyclicBarrier start = new java.util.concurrent.CyclicBarrier(items.length);
        List<Throwable> errors = new CopyOnWriteArrayList<>();
        List<String> statuses = new CopyOnWriteArrayList<>();
        List<Thread> threads = new ArrayList<>();
        for (long item : items) {
            Thread t = new Thread(() -> {
                try {
                    start.await();
                    statuses.add(admin.requestForceRefund(force(o, item, rid(), 9L))
                            .review()
                            .status());
                } catch (Throwable e) {
                    errors.add(e);
                }
            });
            threads.add(t);
            t.start();
        }
        for (Thread t : threads) {
            t.join(60_000);
        }
        assertThat(errors).isEmpty();
        assertThat(statuses).hasSize(3).containsOnly("AUTO_APPROVED"); // 累计 200 未超过 500
    }

    /** 回归（review-reverse）：说明与复核备注可空（列可空），修复前截断空值抛 NPE（接口 500）。 */
    @Test
    @Order(46)
    void forceRefundAcceptsEmptyDescriptionAndReviewRemark() {
        long user = nextUser();
        long big = nextItem();
        Seeded o = seed(user, "SHIPPED", daysAgo(6), daysAgo(3), "0", new Line(big, "GOODS", 1, "640.00", "0"));
        AftersaleAdminApi.ForceRefundResult pending =
                admin.requestForceRefund(new AftersaleAdminApi.PlatformAftersaleCommand(
                        rid(),
                        9L,
                        o.orderNo(),
                        AftersaleType.REFUND_ONLY_SHIPPED,
                        List.of(item(big, 1)),
                        "OTHER",
                        null,
                        null,
                        true));
        assertThat(pending.review().status()).isEqualTo("PENDING");
        assertThat(pending.review().description()).isNull();
        AftersaleAdminApi.ForceRefundResult rejected = admin.reviewForceRefund(
                new AftersaleAdminApi.ForceRefundReviewCommand(pending.review().reviewNo(), 10L, false, null));
        assertThat(rejected.review().status()).isEqualTo("REJECTED");
        assertThat(rejected.review().reviewRemark()).isNull();
    }

    // ================================================================ 售后跟进 E27–E30（变更 iteration-5 #710–#713）

    long logCount(String no, String action) {
        return jdbc.sql("SELECT COUNT(*) FROM aftersale_log WHERE aftersale_no = ? AND action = ?")
                .params(no, action)
                .query(Long.class)
                .single();
    }

    long caseCount(String no, String source) {
        return jdbc.sql("SELECT COUNT(*) FROM cs_case WHERE aftersale_no = ? AND source_type = ?")
                .params(no, source)
                .query(Long.class)
                .single();
    }

    Map<String, Object> shipmentRow(String no) {
        return jdbc.sql("SELECT * FROM return_shipment WHERE aftersale_no = ?")
                .param(no)
                .query()
                .singleRow();
    }

    /** 补运费税（seed 只写 FREIGHT）并调高子单与父单实付。 */
    void addFreightTax(Seeded o, String tax) {
        detail(o.parentOrderNo(), o.orderNo(), null, "TAX", tax, "", null);
        jdbc.sql("UPDATE trade_order SET pay_amount = pay_amount + ? WHERE order_no = ?")
                .params(new BigDecimal(tax), o.orderNo())
                .update();
        jdbc.sql("UPDATE parent_order SET total_pay_amount = total_pay_amount + ? WHERE parent_order_no = ?")
                .params(new BigDecimal(tax), o.parentOrderNo())
                .update();
    }

    BigDecimal freightSplit(String no, String component) {
        return jdbc.sql(
                        "SELECT IFNULL(SUM(amount), 0) FROM aftersale_refund_split WHERE aftersale_no = ? AND item_id = 0"
                                + " AND component = ?")
                .params(no, component)
                .query(BigDecimal.class)
                .single();
    }

    /**
     * E27：未收到货 / 丢件退全款含运费与运费税，运费由卖家承担（seller_borne_freight）；只退部分行时子单最后一张才退运费。
     * dev 实测订单：$12 商品（税 0.35）+ $5.95 运费（运费税 0.29）= 18.59，修复前 INR 只退 12.35。
     */
    @Test
    @Order(50)
    void notReceivedAndLostRefundsIncludeShippingBorneBySeller() throws Exception {
        FULFILLMENT.packages = List.of();
        long user = nextUser();
        long a = nextItem();
        Seeded o = seed(user, "SHIPPED", daysAgo(20), null, "5.95", new Line(a, "GOODS", 1, "12.00", "0.35"));
        addFreightTax(o, "0.29");
        AftersaleView inr = buyer.reportNotReceived(new AftersaleBuyerApi.ReportNotReceivedCommand(
                rid(), user, o.orderNo(), List.of(), false, "never came", List.of()));
        assertThat(inr.status()).isEqualTo(AftersaleStatus.REFUNDING);
        assertThat(refundTotal(inr.aftersaleNo())).isEqualByComparingTo("18.59");
        assertThat((BigDecimal) row(inr.aftersaleNo()).get("refund_freight_amount"))
                .isEqualByComparingTo("6.24");
        assertThat((BigDecimal) row(inr.aftersaleNo()).get("seller_borne_freight"))
                .isEqualByComparingTo("6.24");
        assertThat(freightSplit(inr.aftersaleNo(), "FREIGHT")).isEqualByComparingTo("5.95");
        assertThat(freightSplit(inr.aftersaleNo(), "TAX")).isEqualByComparingTo("0.29");
        refundSucceeds(inr.aftersaleNo());
        assertThat(events.of(AftersaleRefunded.class)).anySatisfy(e -> {
            assertThat(e.aftersaleNo()).isEqualTo(inr.aftersaleNo());
            assertThat(e.refundFreight()).isEqualTo(Money.usd("6.24"));
        });
        // 运费锁随终态释放
        assertThat(jdbc.sql("SELECT COUNT(*) FROM aftersale_freight_lock WHERE order_no = ?")
                        .param(o.orderNo())
                        .query(Long.class)
                        .single())
                .isZero();

        // 只退部分行：第一张不退运费，退完最后一件的那张退运费
        long user2 = nextUser();
        long b = nextItem();
        long c = nextItem();
        Seeded two = seed(
                user2,
                "SHIPPED",
                daysAgo(20),
                null,
                "5.95",
                new Line(b, "GOODS", 1, "12.00", "0.35"),
                new Line(c, "GOODS", 1, "20.00", "0"));
        addFreightTax(two, "0.29");
        AftersaleView first = buyer.reportNotReceived(new AftersaleBuyerApi.ReportNotReceivedCommand(
                rid(), user2, two.orderNo(), List.of(item(b, 1)), false, null, List.of()));
        assertThat(refundTotal(first.aftersaleNo())).isEqualByComparingTo("12.35");
        assertThat((BigDecimal) row(first.aftersaleNo()).get("refund_freight_amount"))
                .isEqualByComparingTo("0");
        refundSucceeds(first.aftersaleNo());
        AftersaleView last = buyer.reportNotReceived(new AftersaleBuyerApi.ReportNotReceivedCommand(
                rid(), user2, two.orderNo(), List.of(item(c, 1)), false, null, List.of()));
        // 同一买家 90 天内第 2 次未收到货：按风控转客服核实；客服同意（不填退运费）时同样按规则退运费，试算与执行一致
        assertThat(last.status()).isEqualTo(AftersaleStatus.WAIT_SELLER_AUDIT);
        AftersaleSellerApi.RefundPreviewView preview =
                seller.previewRefund(new AftersaleSellerApi.RefundPreviewQuery(1L, last.aftersaleNo(), null, null));
        assertThat(preview.refundFreight()).isEqualTo(Money.usd("6.24"));
        assertThat(preview.refundTotal()).isEqualTo(Money.usd("26.24"));
        seller.approve(new AftersaleSellerApi.ApproveAftersaleCommand(
                rid(), 1L, 9L, last.aftersaleNo(), null, null, null, null, false));
        awaitStatus(last.aftersaleNo(), AftersaleStatus.REFUNDING);
        assertThat(refundTotal(last.aftersaleNo())).isEqualByComparingTo("26.24");
        assertThat((BigDecimal) row(last.aftersaleNo()).get("seller_borne_freight"))
                .isEqualByComparingTo("6.24");
        refundSucceeds(last.aftersaleNo());

        // 丢件 3 天未选默认退款：同样退运费
        long user3 = nextUser();
        long d = nextItem();
        Seeded lostOrder = seed(user3, "SHIPPED", daysAgo(12), null, "5.95", new Line(d, "GOODS", 1, "12.00", "0.35"));
        addFreightTax(lostOrder, "0.29");
        publish(new PackageLost(
                DomainEvent.newEventId(),
                "PKF" + d,
                Instant.now(),
                lostOrder.orderNo(),
                user3,
                "DF" + d,
                "PKF" + d,
                List.of(new LineQuantity(d, Quantity.ONE)),
                daysAgo(8),
                "self.vsmall.2c"));
        String lost = aftersaleOfOrder(lostOrder.orderNo());
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(row(lost).get("sub_node")).isEqualTo("LOST_CHOICE"));
        expire(lost);
        runJob("timeout");
        awaitStatus(lost, AftersaleStatus.REFUNDING);
        assertThat(refundTotal(lost)).isEqualByComparingTo("18.59");
        assertThat((BigDecimal) row(lost).get("seller_borne_freight")).isEqualByComparingTo("6.24");
        refundSucceeds(lost);
    }

    AftersaleView applyPrepaidReturn(long user, Seeded o, long itemId, int qty) {
        return buyer.apply(new AftersaleBuyerApi.ApplyAftersaleCommand(
                rid(),
                user,
                o.orderNo(),
                AftersaleType.RETURN_REFUND,
                List.of(item(itemId, qty)),
                List.of(),
                "NO_LONGER_NEEDED",
                null,
                List.of(),
                ReturnMethod.PREPAID_LABEL));
    }

    /** E28：面单购买失败——可重试的按退避由补偿任务重试，不可重试或重试用尽转客服 RETURN_LABEL_FAILED（只建一次），买家可改自寄。 */
    @Test
    @Order(51)
    void returnLabelFailuresAreRetriedThenHandedToCustomerServiceOnce() throws Exception {
        java.util.function.Function<String, RuntimeException> failure = reason -> new BizException(
                com.yuanyuan.fulfillment.api.FulfillmentError.FUL_RETURN_LABEL_FAILED,
                "We couldn't create a return label.",
                Map.of("reason", reason));
        try {
            // ① 承运商临时错误：退避重试，第 3 次仍失败转客服
            long user = nextUser();
            long a = nextItem();
            Seeded o = seed(user, "SHIPPED", daysAgo(6), daysAgo(3), "0", new Line(a, "GOODS", 2, "60.00", "0"));
            FULFILLMENT.onCreateLabel = x -> {
                throw failure.apply("PROVIDER_ERROR");
            };
            long before = FULFILLMENT.count("createReturnLabel");
            String no = applyPrepaidReturn(user, o, a, 1).aftersaleNo();
            await().atMost(Duration.ofSeconds(20))
                    .untilAsserted(() -> assertThat(((Number) shipmentRow(no).get("label_fail_count")).intValue())
                            .isEqualTo(1));
            assertThat(shipmentRow(no).get("label_fail_reason")).isEqualTo("PROVIDER_ERROR");
            assertThat(shipmentRow(no).get("label_retry_at")).isNotNull();
            assertThat(buyer.detail(user, no).returnShipment().labelIssue()).isEqualTo("RETRYING");
            // 买家取面单：再试一次仍失败，提示稍后自动重试或自寄
            assertThatThrownBy(() -> buyer.getReturnLabel(user, no))
                    .hasFieldOrPropertyWithValue("code", "AFTERSALE_RETURN_LABEL_FAILED")
                    .hasMessageContaining("try again");
            assertThat(((Number) shipmentRow(no).get("label_fail_count")).intValue())
                    .isEqualTo(2);
            assertThat(caseCount(no, "RETURN_LABEL_FAILED")).isZero();
            // 未到重试时间：补偿任务不动
            runJob("compensate");
            assertThat(FULFILLMENT.count("createReturnLabel")).isEqualTo(before + 2);
            jdbc.sql("UPDATE return_shipment SET label_retry_at = ? WHERE aftersale_no = ?")
                    .params(LocalDateTime.now(ZoneOffset.UTC).minusMinutes(1), no)
                    .update();
            runJob("compensate");
            assertThat(FULFILLMENT.count("createReturnLabel")).isEqualTo(before + 3);
            assertThat(shipmentRow(no).get("label_failed_at")).isNotNull();
            assertThat(shipmentRow(no).get("label_retry_at")).isNull();
            assertThat(caseCount(no, "RETURN_LABEL_FAILED")).isEqualTo(1L);
            assertThat(logCount(no, "RETURN_LABEL_FAILED")).isEqualTo(1L);
            assertThat(buyer.detail(user, no).returnShipment().labelIssue()).isEqualTo("FAILED");
            assertThat(buyer.detail(user, no).timeline())
                    .anySatisfy(l -> assertThat(l.action()).isEqualTo(AftersaleAction.RETURN_LABEL_FAILED));
            // 最终失败后不再购买：买家取面单直接提示自寄，补偿任务不再扫
            assertThatThrownBy(() -> buyer.getReturnLabel(user, no))
                    .hasFieldOrPropertyWithValue("code", "AFTERSALE_RETURN_LABEL_FAILED")
                    .hasMessageContaining("ship the item yourself");
            runJob("compensate");
            assertThat(FULFILLMENT.count("createReturnLabel")).isEqualTo(before + 3);
            assertThat(caseCount(no, "RETURN_LABEL_FAILED")).isEqualTo(1L);
            assertThat(status(no)).isEqualTo("WAIT_BUYER_RETURN");
            // 买家改自寄继续退货
            AftersaleView self = buyer.submitReturnShipment(
                    new AftersaleBuyerApi.SubmitReturnShipmentCommand(rid(), user, no, "USPS", "9400LF" + a));
            assertThat(self.status()).isEqualTo(AftersaleStatus.WAIT_SELLER_RECEIVE);
            assertThat(buyer.detail(user, no).returnShipment().labelIssue()).isNull();

            // ② 承运商拒收（不可重试）：第一次失败即转客服，不再重试
            long user2 = nextUser();
            long b = nextItem();
            Seeded o2 = seed(user2, "SHIPPED", daysAgo(6), daysAgo(3), "0", new Line(b, "GOODS", 1, "60.00", "0"));
            FULFILLMENT.onCreateLabel = x -> {
                throw failure.apply("CARRIER_REJECTED");
            };
            String no2 = applyPrepaidReturn(user2, o2, b, 1).aftersaleNo();
            await().atMost(Duration.ofSeconds(20))
                    .untilAsserted(() ->
                            assertThat(caseCount(no2, "RETURN_LABEL_FAILED")).isEqualTo(1L));
            assertThat(shipmentRow(no2).get("label_retry_at")).isNull();
            assertThat(row(no2).get("case_no")).isNotNull();
            assertThat((BigDecimal) row(no2).get("return_label_fee")).isEqualByComparingTo("0");

            // ③ 一次临时失败（非业务异常）后重试成功：清空失败记录
            long user3 = nextUser();
            long c = nextItem();
            Seeded o3 = seed(user3, "SHIPPED", daysAgo(6), daysAgo(3), "0", new Line(c, "GOODS", 1, "60.00", "0"));
            FULFILLMENT.onCreateLabel = x -> {
                throw new IllegalStateException("carrier timeout");
            };
            String no3 = applyPrepaidReturn(user3, o3, c, 1).aftersaleNo();
            await().atMost(Duration.ofSeconds(20))
                    .untilAsserted(() ->
                            assertThat(shipmentRow(no3).get("label_retry_at")).isNotNull());
            FULFILLMENT.onCreateLabel = x -> {};
            jdbc.sql("UPDATE return_shipment SET label_retry_at = ? WHERE aftersale_no = ?")
                    .params(LocalDateTime.now(ZoneOffset.UTC).minusMinutes(1), no3)
                    .update();
            runJob("compensate");
            Map<String, Object> ok = shipmentRow(no3);
            assertThat(ok.get("label_url")).isNotNull();
            assertThat(((Number) ok.get("label_fail_count")).intValue()).isZero();
            assertThat(ok.get("label_retry_at")).isNull();
            assertThat(caseCount(no3, "RETURN_LABEL_FAILED")).isZero();
        } finally {
            FULFILLMENT.onCreateLabel = x -> {};
        }
    }

    /** 申请退货 → 面单 → 首扫；返回售后单号。 */
    String returnScanned(long user, Seeded o, long itemId, int qty) {
        String no = applyPrepaidReturn(user, o, itemId, qty).aftersaleNo();
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(buyer.getReturnLabel(user, no)).isNotNull());
        publish(new ReturnShipmentScanned(
                DomainEvent.newEventId(),
                no,
                Instant.now(),
                no,
                "USPS",
                "9400" + itemId,
                Instant.now(),
                "self.vsmall.2c"));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(status(no)).isIn("REFUNDING", "WAIT_SELLER_RECEIVE"));
        return no;
    }

    void overdueInTransit(String no) {
        jdbc.sql("UPDATE return_shipment SET in_transit_deadline_at = ? WHERE aftersale_no = ?")
                .params(LocalDateTime.now(ZoneOffset.UTC).minusMinutes(1), no)
                .update();
    }

    /**
     * E29：退货在途超时转客服 RETURN_IN_TRANSIT，不限售后单状态——首扫即退已退款的单也转（标明已退款、货未到仓）；
     * 未退款的单节点超时与在途扫描同一轮命中只转一次；已签收不转；重复执行不重复建单、不重复记日志。
     */
    @Test
    @Order(52)
    void overdueReturnsGoToCustomerServiceOnceEvenAfterRefundOnScan() throws Exception {
        // (a) 首扫即退（$30 ≤ $100）：退款后货一直不到仓
        long user = nextUser();
        long a = nextItem();
        Seeded o = seed(user, "SHIPPED", daysAgo(6), daysAgo(3), "0", new Line(a, "GOODS", 1, "30.00", "0"));
        String refunded = returnScanned(user, o, a, 1);
        awaitStatus(refunded, AftersaleStatus.REFUNDING);
        refundSucceeds(refunded);
        overdueInTransit(refunded);
        runJob("timeout");
        assertThat(caseCount(refunded, "RETURN_IN_TRANSIT")).isEqualTo(1L);
        assertThat(jdbc.sql("SELECT subject FROM cs_case WHERE aftersale_no = ? AND source_type = 'RETURN_IN_TRANSIT'")
                        .param(refunded)
                        .query(String.class)
                        .single())
                .contains("refunded");
        assertThat(status(refunded)).isEqualTo("REFUNDED");
        assertThat(shipmentRow(refunded).get("overdue_case_at")).isNotNull();
        assertThat(logCount(refunded, "RETURN_OVERDUE")).isEqualTo(1L);
        runJob("timeout");
        assertThat(caseCount(refunded, "RETURN_IN_TRANSIT")).isEqualTo(1L);
        assertThat(logCount(refunded, "RETURN_OVERDUE")).isEqualTo(1L);
        assertThat(logCount(refunded, "TRANSFERRED_TO_CS")).isEqualTo(1L);

        // (b) 超过首扫即退阈值（4 × $30 = $120）：首扫不退款；节点超时与在途扫描同一轮命中也只转一次
        long user2 = nextUser();
        long b = nextItem();
        Seeded o2 = seed(user2, "SHIPPED", daysAgo(6), daysAgo(3), "0", new Line(b, "GOODS", 4, "30.00", "0"));
        String pending = returnScanned(user2, o2, b, 4);
        assertThat(status(pending)).isEqualTo("WAIT_SELLER_RECEIVE");
        expire(pending);
        overdueInTransit(pending);
        runJob("timeout");
        assertThat(caseCount(pending, "RETURN_IN_TRANSIT")).isEqualTo(1L);
        assertThat(logCount(pending, "TRANSFERRED_TO_CS")).isEqualTo(1L);
        assertThat(status(pending)).isEqualTo("WAIT_SELLER_RECEIVE");
        assertThat(row(pending).get("refund_no")).isNull();
        assertThat(row(pending).get("node_deadline_at")).isNull();
        runJob("timeout");
        assertThat(logCount(pending, "TRANSFERRED_TO_CS")).isEqualTo(1L);

        // (c) 已签收：不转
        long user3 = nextUser();
        long c = nextItem();
        Seeded o3 = seed(user3, "SHIPPED", daysAgo(6), daysAgo(3), "0", new Line(c, "GOODS", 4, "30.00", "0"));
        String signed = returnScanned(user3, o3, c, 4);
        publish(new ReturnShipmentSigned(
                DomainEvent.newEventId(),
                signed,
                Instant.now(),
                signed,
                "PKS" + c,
                Instant.now(),
                "08817",
                null,
                "self.vsmall.2c"));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(
                        () -> assertThat(shipmentRow(signed).get("signed_at")).isNotNull());
        overdueInTransit(signed);
        runJob("timeout");
        assertThat(caseCount(signed, "RETURN_IN_TRANSIT")).isZero();

        // (d) 首扫即退后签收事件一直没来、仓库按实物补验收：已到仓，不转
        long user4 = nextUser();
        long e = nextItem();
        Seeded o4 = seed(user4, "SHIPPED", daysAgo(6), daysAgo(3), "0", new Line(e, "GOODS", 1, "30.00", "0"));
        String inspected = returnScanned(user4, o4, e, 1);
        awaitStatus(inspected, AftersaleStatus.REFUNDING);
        refundSucceeds(inspected);
        seller.inspect(new AftersaleSellerApi.InspectCommand(
                rid(), 1L, 7L, inspected, InspectResult.RESELLABLE, "ok", List.of(), List.of(e), Map.of(), Map.of()));
        // 验收时补记到仓（signed_at 取验收时间），扫描同时排除已验收的
        assertThat(shipmentRow(inspected).get("inspected_at")).isNotNull();
        jdbc.sql("UPDATE return_shipment SET signed_at = NULL WHERE aftersale_no = ?")
                .param(inspected)
                .update();
        overdueInTransit(inspected);
        runJob("timeout");
        assertThat(caseCount(inspected, "RETURN_IN_TRANSIT")).isZero();
    }

    /**
     * E30：退货包裹轨迹异常（ReturnShipmentException）——买家可见日志；首扫即退已退款的立即转客服 RETURN_EXCEPTION（只一次）；
     * 未退款的一般异常只记录，退回发件人转客服。
     */
    @Test
    @Order(53)
    void returnTrackExceptionsAreRecordedAndRefundedOnesGoToCustomerService() {
        long user = nextUser();
        long a = nextItem();
        Seeded o = seed(user, "SHIPPED", daysAgo(6), daysAgo(3), "0", new Line(a, "GOODS", 1, "30.00", "0"));
        String refunded = returnScanned(user, o, a, 1);
        awaitStatus(refunded, AftersaleStatus.REFUNDING);
        refundSucceeds(refunded);
        publish(new ReturnShipmentException(
                DomainEvent.newEventId(),
                refunded,
                Instant.now(),
                refunded,
                "PKX" + a,
                "EXCEPTION",
                "failure",
                Instant.now(),
                "self.vsmall.2c"));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() ->
                        assertThat(caseCount(refunded, "RETURN_EXCEPTION")).isEqualTo(1L));
        assertThat(shipmentRow(refunded).get("track_exception")).isEqualTo("EXCEPTION");
        assertThat(buyer.detail(user, refunded).timeline())
                .anySatisfy(l -> assertThat(l.action()).isEqualTo(AftersaleAction.RETURN_EXCEPTION));
        assertThat(buyer.detail(user, refunded).returnShipment().trackException())
                .isEqualTo("EXCEPTION");
        // 又一次异常（新事件）：再记日志，不重复建单
        publish(new ReturnShipmentException(
                DomainEvent.newEventId(),
                refunded,
                Instant.now(),
                refunded,
                "PKX" + a,
                "RETURN_TO_SENDER",
                "return_to_sender",
                Instant.now(),
                "self.vsmall.2c"));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(
                        () -> assertThat(logCount(refunded, "RETURN_EXCEPTION")).isEqualTo(2L));
        assertThat(caseCount(refunded, "RETURN_EXCEPTION")).isEqualTo(1L);

        // 未退款：一般异常只记录
        long user2 = nextUser();
        long b = nextItem();
        Seeded o2 = seed(user2, "SHIPPED", daysAgo(6), daysAgo(3), "0", new Line(b, "GOODS", 4, "30.00", "0"));
        String pending = returnScanned(user2, o2, b, 4);
        assertThat(status(pending)).isEqualTo("WAIT_SELLER_RECEIVE");
        publish(new ReturnShipmentException(
                DomainEvent.newEventId(),
                pending,
                Instant.now(),
                pending,
                "PKY" + b,
                "EXCEPTION",
                "failure",
                Instant.now(),
                "self.vsmall.2c"));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(
                        () -> assertThat(logCount(pending, "RETURN_EXCEPTION")).isEqualTo(1L));
        assertThat(caseCount(pending, "RETURN_EXCEPTION")).isZero();
        assertThat(status(pending)).isEqualTo("WAIT_SELLER_RECEIVE");
        // 未退款：退回发件人转客服联系买家
        publish(new ReturnShipmentException(
                DomainEvent.newEventId(),
                pending,
                Instant.now(),
                pending,
                "PKY" + b,
                "RETURN_TO_SENDER",
                "return_to_sender",
                Instant.now(),
                "self.vsmall.2c"));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(
                        () -> assertThat(caseCount(pending, "RETURN_EXCEPTION")).isEqualTo(1L));
    }

    @org.springframework.boot.test.web.server.LocalServerPort
    int port;

    /** 后台接口（真实 HTTP）：发起 → 本人复核 403 → 另一名有 aftersale:force_refund 的员工复核通过；两步都记审计。 */
    @Test
    @Order(44)
    void forceRefundReviewOverHttpIsAuditedAndRejectsSelfReview() throws Exception {
        long user = nextUser();
        long big = nextItem();
        Seeded o = seed(user, "SHIPPED", daysAgo(6), daysAgo(3), "0", new Line(big, "GOODS", 1, "620.00", "0"));
        AdminClient first = AdminClient.login(port, "admin@example.test", "Test-Admin-Password-1");
        tools.jackson.databind.JsonNode created = first.ok(
                "POST",
                "/api/admin/v1/system/accounts",
                "{\"loginEmail\":\"cs.lead@example.test\",\"name\":\"CS Lead\",\"roleIds\":[\"1\"]}");
        AdminClient second = AdminClient.login(
                port, "cs.lead@example.test", created.get("initialPassword").asString());

        tools.jackson.databind.JsonNode requested = first.ok(
                "POST",
                "/api/admin/v1/aftersales/on-behalf",
                "{\"orderNo\":\"" + o.orderNo() + "\",\"type\":\"REFUND_ONLY_SHIPPED\",\"items\":[{\"itemId\":\"" + big
                        + "\",\"quantity\":\"1\"}],\"reasonCode\":\"OTHER\",\"description\":\"ruling\",\"force\":true}");
        String reviewNo = requested.get("reviewNo").asString();
        assertThat(requested.get("reviewStatus").asString()).isEqualTo("PENDING");
        assertThat(requested.get("aftersaleNo").isNull()).isTrue();

        tools.jackson.databind.JsonNode mine = first.ok("GET", "/api/admin/v1/aftersales/force-refund-reviews", null);
        assertThat(mine.toString()).contains(reviewNo).contains("\"amount\":\"620.00\"");
        assertThat(find(mine, reviewNo).get("reviewable").asBoolean()).isFalse(); // 发起人
        assertThat(find(
                                second.ok("GET", "/api/admin/v1/aftersales/force-refund-reviews?status=PENDING", null),
                                reviewNo)
                        .get("reviewable")
                        .asBoolean())
                .isTrue();

        java.net.http.HttpResponse<String> self = first.send(
                "POST", "/api/admin/v1/aftersales/force-refund-reviews/" + reviewNo + "/review", "{\"approved\":true}");
        assertThat(self.statusCode()).as(self.body()).isEqualTo(403);
        assertThat(self.body()).contains("AFTERSALE_SELF_REVIEW");
        java.net.http.HttpResponse<String> missing =
                second.send("POST", "/api/admin/v1/aftersales/force-refund-reviews/" + reviewNo + "/review", "{}");
        assertThat(missing.statusCode()).isEqualTo(400);

        tools.jackson.databind.JsonNode done = second.ok(
                "POST",
                "/api/admin/v1/aftersales/force-refund-reviews/" + reviewNo + "/review",
                "{\"approved\":true,\"remark\":\"evidence checked\"}");
        assertThat(done.get("reviewStatus").asString()).isEqualTo("APPROVED");
        assertThat(done.get("status").asString()).isEqualTo("REFUNDING");
        assertThat(jdbc.sql("SELECT action FROM operation_log WHERE target_id = ? ORDER BY id")
                        .param(reviewNo)
                        .query(String.class)
                        .list())
                .containsExactly(
                        "aftersale:force-refund:request",
                        "aftersale:force-refund:review",
                        "aftersale:force-refund:review");
    }

    static tools.jackson.databind.JsonNode find(tools.jackson.databind.JsonNode list, String reviewNo) {
        for (tools.jackson.databind.JsonNode n : list) {
            if (reviewNo.equals(n.get("reviewNo").asString())) {
                return n;
            }
        }
        throw new AssertionError("review " + reviewNo + " not listed: " + list);
    }

    /** 员工浏览器：Cookie + XSRF 双提交，登录时首次绑定 TOTP。 */
    static final class AdminClient {
        final int port;
        final java.net.CookieManager cookies = new java.net.CookieManager(null, java.net.CookiePolicy.ACCEPT_ALL);
        final java.net.http.HttpClient http =
                java.net.http.HttpClient.newBuilder().cookieHandler(cookies).build();
        static final tools.jackson.databind.json.JsonMapper JSON =
                tools.jackson.databind.json.JsonMapper.builder().build();

        AdminClient(int port) {
            this.port = port;
        }

        static AdminClient login(int port, String email, String password) throws Exception {
            AdminClient c = new AdminClient(port);
            c.send("GET", "/api/admin/v1/session", null);
            tools.jackson.databind.JsonNode first = JSON.readTree(c.send(
                            "POST",
                            "/api/admin/v1/auth/login",
                            "{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}")
                    .body());
            java.net.http.HttpResponse<String> enrolled = c.send(
                    "POST",
                    "/api/admin/v1/auth/mfa/enroll",
                    "{\"enrollToken\":\"" + first.get("enrollToken").asString() + "\",\"totp\":\""
                            + AccountFlowIntegrationTest.totp(
                                    first.get("totpSecret").asString(), 0) + "\"}");
            assertThat(enrolled.statusCode()).as(enrolled.body()).isEqualTo(200);
            // 新建员工首次登录须先改密，改密前业务接口一律 403（变更 iteration-5 #1027）
            if (JSON.readTree(enrolled.body())
                    .path("session")
                    .path("mustChangePassword")
                    .asBoolean()) {
                java.net.http.HttpResponse<String> changed = c.send(
                        "POST",
                        "/api/admin/v1/auth/password",
                        "{\"currentPassword\":\"" + password + "\",\"newPassword\":\"Staff-" + UUID.randomUUID()
                                + "\"}");
                assertThat(changed.statusCode()).as(changed.body()).isEqualTo(204);
            }
            return c;
        }

        java.net.http.HttpResponse<String> send(String method, String path, String body) throws Exception {
            java.net.http.HttpRequest.Builder b = java.net.http.HttpRequest.newBuilder(
                            java.net.URI.create("http://localhost:" + port + path))
                    .header("Content-Type", "application/json")
                    .method(
                            method,
                            body == null
                                    ? java.net.http.HttpRequest.BodyPublishers.noBody()
                                    : java.net.http.HttpRequest.BodyPublishers.ofString(body));
            cookies.getCookieStore().getCookies().stream()
                    .filter(k -> k.getName().equals("XSRF-TOKEN"))
                    .findFirst()
                    .ifPresent(k -> b.header("X-XSRF-TOKEN", k.getValue()));
            if (!"GET".equals(method)) {
                b.header("Idempotency-Key", UUID.randomUUID().toString());
            }
            return http.send(b.build(), java.net.http.HttpResponse.BodyHandlers.ofString());
        }

        tools.jackson.databind.JsonNode ok(String method, String path, String body) throws Exception {
            java.net.http.HttpResponse<String> r = send(method, path, body);
            assertThat(r.statusCode())
                    .as(method + " " + path + " → " + r.body())
                    .isBetween(200, 299);
            return JSON.readTree(r.body());
        }
    }
}
