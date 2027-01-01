package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.aftersale.api.AftersaleBuyerApi;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.aftersale.api.AftersaleView;
import com.yuanyuan.aftersale.api.ItemApply;
import com.yuanyuan.aftersale.api.ReturnMethod;
import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.model.CooperationMode;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.events.aftersale.AftersaleChoiceRequired;
import com.yuanyuan.events.aftersale.AftersaleClosed;
import com.yuanyuan.events.aftersale.AftersaleCreated;
import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.aftersale.AftersaleReshipped;
import com.yuanyuan.events.aftersale.AftersaleStatusChanged;
import com.yuanyuan.events.channel.logistics.ChannelTrackingEvent;
import com.yuanyuan.events.channel.logistics.TrackingPoint;
import com.yuanyuan.events.fulfillment.DeliveryLabeled;
import com.yuanyuan.events.fulfillment.FulfillmentFailed;
import com.yuanyuan.events.fulfillment.FulfillmentSucceeded;
import com.yuanyuan.events.fulfillment.LogisticsException;
import com.yuanyuan.events.fulfillment.OrderDelivered;
import com.yuanyuan.events.fulfillment.OrderShipped;
import com.yuanyuan.events.fulfillment.PackageDelivered;
import com.yuanyuan.events.fulfillment.PackageShipped;
import com.yuanyuan.events.fulfillment.PackageTrackingRecovered;
import com.yuanyuan.events.fulfillment.ReshipDeliveryShipped;
import com.yuanyuan.events.fulfillment.ReturnShipmentScanned;
import com.yuanyuan.events.fulfillment.ReturnShipmentSigned;
import com.yuanyuan.events.fulfillment.ShipmentPickedUp;
import com.yuanyuan.events.fulfillment.ShippingLabelCharged;
import com.yuanyuan.events.fulfillment.WorkOrderCreated;
import com.yuanyuan.events.inventory.AllocationReallocated;
import com.yuanyuan.events.payment.RefundSucceeded;
import com.yuanyuan.events.product.OfferChangeType;
import com.yuanyuan.events.product.OfferChanged;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.fulfillment.api.FulfillmentApi.FulfillCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.FulfillmentLineDto;
import com.yuanyuan.fulfillment.api.FulfillmentApi.PostalAddressDto;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi;
import com.yuanyuan.fulfillment.application.FulfillmentJobs;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.inventory.api.StockManageApi;
import com.yuanyuan.payment.api.PaymentApi;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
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
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.modulith.events.core.EventSerializer;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 履约单、发货单与售后单的业务身份（平台 SPI 计划 A5，变更 platform-spi #30–#36；MySQL + Redis + easypost-mock）：
 * 交易、履约、库存、售后为真实实现，支付用 {@link AftersaleTestDoubles.Payment}（退款不连 Stripe）。
 *
 * <ul>
 *   <li>实物（平台配送）：订单按交易表结构落库，经交易真实的 OrderPaid 监听建履约单——履约单、发货单的 biz_code 原样取自子单
 *       （故意用与解析规则不同的值，证明是拷贝而不是按卖家与履约类型重新推算）；打单的 DeliveryLabeled、ShippingLabelCharged，
 *       改派拆出单、补发单、退货面单都带同一身份
 *   <li>实物（商家配送）：商家发货与签收的 PackageShipped、OrderShipped、PackageDelivered、OrderDelivered
 *   <li>送装一体与上门服务：实物履约单、送装发货单与 SERVICE_APPOINTMENT 履约单同一身份
 *   <li>服务券与凭证：VirtualFulfiller 建的履约单与 FulfillmentSucceeded / FulfillmentFailed
 *   <li>售后：未发货仅退款的售后单取原子单身份（TradeInternalApi.getOrderForAftersale），AftersaleCreated、AftersaleStatusChanged、
 *       AftersaleRefunded 带同一身份
 *   <li>事件格式兼容：A5 之前登记、尚未投递的 15 种事件（夹具 {@code events/pre-biz-code/}）反序列化 bizCode 为空串
 * </ul>
 *
 * 存量回填（迁移 V202612229030 / 9040）见 {@link FulfillmentAftersaleBizCodeMigrationIntegrationTest}。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0", "shop.messaging.routes.email=capture"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class FulfillmentAftersaleBizCodeIntegrationTest {

    static final long SELLER = 1L;
    static final long WH = 1L;
    static final long OFFER = 97101L;
    static final long PRODUCT = 87101L;
    static final AftersaleTestDoubles.Payment PAYMENT = new AftersaleTestDoubles.Payment();
    static final AtomicLong IDS = new AtomicLong(9_300_000_000L);

    @SuppressWarnings("resource")
    static final GenericContainer<?> EASYPOST = SharedContainers.easyPostMock();

    @DynamicPropertySource
    static void easypost(DynamicPropertyRegistry r) {
        EASYPOST.start();
        r.add(
                "shop.channel.easypost.base-url",
                () -> "http://" + EASYPOST.getHost() + ":" + EASYPOST.getMappedPort(12112));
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
        AccountFlowIntegrationTest.CapturingEmailSender capturingEmailSender() {
            return new AccountFlowIntegrationTest.CapturingEmailSender();
        }

        @Bean
        @Primary
        PaymentApi bizCodePayment(ApplicationContext ctx) {
            return PAYMENT.create(AftersaleTestDoubles.real(ctx, PaymentApi.class));
        }

        @Bean
        Events bizCodeEvents() {
            return new Events();
        }
    }

    /** 履约与售后发出的事件。 */
    static class Events {
        final List<DomainEvent> received = new CopyOnWriteArrayList<>();

        @RecordedAfterCommit
        public void on(DomainEvent e) {
            String pkg = e.getClass().getPackageName();
            if (pkg.equals("com.yuanyuan.events.fulfillment") || pkg.equals("com.yuanyuan.events.aftersale")) {
                received.add(e);
            }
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
    StockApi stock;

    @Autowired
    StockManageApi stockManage;

    @Autowired
    FulfillmentApi fulfillment;

    @Autowired
    SellerFulfillmentApi sellerFulfillment;

    @Autowired
    AftersaleBuyerApi buyer;

    @Autowired
    Events events;

    @Autowired
    EventSerializer eventSerializer;

    FulfillmentJobs jobs;

    @BeforeAll
    void setUp() {
        jobs = TestJobs.create(ctx, FulfillmentJobs.class);
        tx.executeWithoutResult(s -> publisher.publishEvent(new OfferChanged(
                DomainEvent.newEventId(),
                String.valueOf(OFFER),
                Instant.now(),
                OFFER,
                PRODUCT,
                SELLER,
                OfferChangeType.CREATED,
                "GOODS",
                FulfillmentType.PHYSICAL,
                false,
                Set.of(),
                1,
                null)));
        await().atMost(Duration.ofSeconds(20))
                .until(() -> count("SELECT COUNT(*) FROM stock WHERE offer_id = " + OFFER) == 1);
        String no = stockManage.submitAdjustment(new StockManageApi.AdjustmentCommand(
                "biz-inbound",
                SELLER,
                WH,
                "INBOUND",
                List.of(new StockManageApi.AdjustmentLine(OFFER, BigDecimal.valueOf(500), BigDecimal.ONE)),
                null,
                null,
                null,
                null,
                1));
        stockManage.confirmAdjustment(SELLER, no, 1);
    }

    // ---------------------------------------------------------------- 实物：平台配送

    @Test
    @Order(1)
    void platformDeliveryCopiesTheOrderBizCodeIntoEveryDocumentAndEvent() {
        // 故意与解析规则（seller 1 + PHYSICAL → self.vsmall.2c）不同：证明履约原样拷贝子单身份，不重新推算
        String biz = "dropship.self.vsmall.2c";
        Seeded o = seed(biz, DeliveryBy.PLATFORM, 2);
        lockAndDeduct(o, 2);
        startFulfillment(o, Instant.now().minus(Duration.ofMinutes(40)));

        String fo = jdbc.sql("SELECT biz_code FROM fulfillment_order WHERE order_no = ?")
                .param(o.orderNo())
                .query(String.class)
                .single();
        assertThat(fo).isEqualTo(biz);
        String deliveryNo = deliveryNos(o.orderNo()).getFirst();
        assertThat(deliveryBiz(deliveryNo)).isEqualTo(biz);

        // 打单：DeliveryLabeled、ShippingLabelCharged(PURCHASE)
        jobs.autoLabel();
        assertThat(jdbc.sql("SELECT status FROM delivery_order WHERE delivery_no = ?")
                        .param(deliveryNo)
                        .query(String.class)
                        .single())
                .isEqualTo("LABELED");
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(events.of(DeliveryLabeled.class))
                    .filteredOn(e -> e.deliveryNo().equals(deliveryNo))
                    .singleElement()
                    .extracting(DeliveryLabeled::bizCode)
                    .isEqualTo(biz);
            assertThat(events.of(ShippingLabelCharged.class))
                    .filteredOn(e -> o.orderNo().equals(e.orderNo()))
                    .isNotEmpty()
                    .allSatisfy(e -> assertThat(e.bizCode()).isEqualTo(biz));
        });

        // 改派拆出单（部分数量）沿用原发货单
        tx.executeWithoutResult(s -> publisher.publishEvent(new AllocationReallocated(
                DomainEvent.newEventId(),
                o.orderNo(),
                Instant.now(),
                o.orderNo(),
                o.itemId(),
                WH,
                9402L,
                BigDecimal.ONE,
                "self.vsmall.2c")));
        await().atMost(Duration.ofSeconds(60))
                .until(() -> deliveryNos(o.orderNo()).size() == 2);

        // 补发单沿用原发货单；退货面单的 ShippingLabelCharged 按子单取身份
        fulfillment.createReshipDelivery(new FulfillmentApi.ReshipCommand(
                "AS-BIZ-" + o.orderNo(),
                o.orderNo(),
                List.of(new FulfillmentApi.ReshipAllocation(o.itemId(), WH, Quantity.of(1))),
                null));
        assertThat(deliveryNos(o.orderNo())).hasSize(3);
        assertThat(jdbc.sql(
                                "SELECT delivery_type, split_by_reallocation, biz_code FROM delivery_order WHERE order_no = ?")
                        .param(o.orderNo())
                        .query()
                        .listOfRows())
                .allSatisfy(r -> assertThat(r.get("biz_code")).isEqualTo(biz))
                .anySatisfy(r -> assertThat(r.get("delivery_type")).isEqualTo("RESHIP"))
                .anySatisfy(r -> assertThat(r.get("split_by_reallocation")).isIn(true, 1, (byte) 1));

        String returnAftersale = "AS-RET-" + o.orderNo();
        fulfillment.createReturnLabel(new FulfillmentApi.CreateReturnLabelCommand(
                returnAftersale,
                o.orderNo(),
                WH,
                List.of(new FulfillmentApi.ReturnLineDto(o.itemId(), Quantity.of(1))),
                false));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(events.of(ShippingLabelCharged.class))
                        .filteredOn(e -> returnAftersale.equals(e.aftersaleNo()))
                        .singleElement()
                        .extracting(ShippingLabelCharged::bizCode)
                        .isEqualTo(biz));
    }

    // ---------------------------------------------------------------- 实物：商家配送（发货与签收）

    @Test
    @Order(2)
    void sellerShipmentAndDeliveryEventsCarryTheBizCode() {
        String biz = "self.vsmall.2c";
        Seeded o = seed(biz, DeliveryBy.SELLER, 1);
        lockAndDeduct(o, 1);
        startFulfillment(o, Instant.now());
        String deliveryNo = deliveryNos(o.orderNo()).getFirst();
        assertThat(deliveryBiz(deliveryNo)).isEqualTo(biz);

        String tracking = "9400111899223" + String.format("%09d", IDS.incrementAndGet() % 1_000_000_000L);
        sellerFulfillment.shipBySeller(new SellerFulfillmentApi.ShipCommand(
                SELLER,
                deliveryNo,
                1,
                List.of(new SellerFulfillmentApi.ShipPackageInput(
                        "USPS",
                        null,
                        null,
                        tracking,
                        List.of(new SellerFulfillmentApi.PackageLine(o.itemId(), Quantity.of(1))))),
                null,
                1L));
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(events.of(PackageShipped.class))
                    .filteredOn(e -> e.orderNo().equals(o.orderNo()))
                    .singleElement()
                    .extracting(PackageShipped::bizCode)
                    .isEqualTo(biz);
            assertThat(events.of(OrderShipped.class))
                    .filteredOn(e -> e.orderNo().equals(o.orderNo()))
                    .singleElement()
                    .extracting(OrderShipped::bizCode)
                    .isEqualTo(biz);
        });

        Instant at = Instant.now();
        tx.executeWithoutResult(s -> publisher.publishEvent(new ChannelTrackingEvent(
                DomainEvent.newEventId(),
                tracking,
                at,
                "easypost",
                "evt-" + tracking,
                null,
                "USPS",
                tracking,
                List.of(new TrackingPoint(
                        at, "DELIVERED", "delivered", "Delivered", "SAN FRANCISCO CA", "94110", false, false)),
                0L,
                null)));
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(events.of(PackageDelivered.class))
                    .filteredOn(e -> e.orderNo().equals(o.orderNo()))
                    .singleElement()
                    .extracting(PackageDelivered::bizCode)
                    .isEqualTo(biz);
            assertThat(events.of(OrderDelivered.class))
                    .filteredOn(e -> e.orderNo().equals(o.orderNo()))
                    .singleElement()
                    .extracting(OrderDelivered::bizCode)
                    .isEqualTo(biz);
        });
    }

    // ---------------------------------------------------------------- 送装一体与上门服务

    @Test
    @Order(3)
    void providerDeliveryAndServiceAppointmentShareTheOrderBizCode() {
        String biz = "self.vsmall.2c";
        String orderNo = "OBZS" + IDS.incrementAndGet();
        String parent = "PBZS" + IDS.get();
        long goods = IDS.incrementAndGet();
        long service = IDS.incrementAndGet();
        lock(orderNo, parent, goods, 1);
        fulfillment.fulfill(command(
                orderNo,
                parent,
                FulfillmentType.PHYSICAL,
                biz,
                List.of(
                        line(goods, "GOODS", null, null, null),
                        line(
                                service,
                                "SERVICE",
                                goods,
                                null,
                                new FulfillmentApi.ServiceLineDto("DELIVERY_INSTALL", Set.of(), null)),
                        line(
                                IDS.incrementAndGet(),
                                "SERVICE",
                                goods,
                                null,
                                new FulfillmentApi.ServiceLineDto("INSTALL", Set.of(), null)))));
        assertThat(jdbc.sql("SELECT fulfillment_type, biz_code FROM fulfillment_order WHERE order_no = ?")
                        .param(orderNo)
                        .query()
                        .listOfRows())
                .extracting(r -> r.get("fulfillment_type") + "=" + r.get("biz_code"))
                .containsExactlyInAnyOrder("PHYSICAL=" + biz, "SERVICE_APPOINTMENT=" + biz);
        assertThat(jdbc.sql("SELECT ship_mode, biz_code FROM delivery_order WHERE order_no = ?")
                        .param(orderNo)
                        .query()
                        .listOfRows())
                .singleElement()
                .satisfies(r -> {
                    assertThat(r.get("ship_mode")).isEqualTo("PROVIDER_DELIVERY");
                    assertThat(r.get("biz_code")).isEqualTo(biz);
                });
    }

    // ---------------------------------------------------------------- 服务券与凭证

    @Test
    @Order(4)
    void voucherAndCredentialFulfillmentsCarryTheBizCode() {
        String voucherOrder = "OBZV" + IDS.incrementAndGet();
        fulfillment.fulfill(command(
                voucherOrder,
                "PBZV" + IDS.get(),
                FulfillmentType.VOUCHER,
                "voucher.self.vsmall.2c",
                List.of(line(
                        IDS.incrementAndGet(),
                        "GOODS",
                        null,
                        Map.of("totalUses", 1, "validDays", 30, "allStores", true),
                        null))));
        assertThat(foBiz(voucherOrder)).isEqualTo("voucher.self.vsmall.2c");
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(events.of(FulfillmentSucceeded.class))
                        .filteredOn(e -> e.orderNo().equals(voucherOrder))
                        .singleElement()
                        .extracting(FulfillmentSucceeded::bizCode)
                        .isEqualTo("voucher.self.vsmall.2c"));

        // 凭证池为空：履约失败（FulfillmentFailed）同样带身份
        String credentialOrder = "OBZC" + IDS.incrementAndGet();
        fulfillment.fulfill(command(
                credentialOrder,
                "PBZC" + IDS.get(),
                FulfillmentType.CREDENTIAL,
                "credential.self.vsmall.2c",
                List.of(line(IDS.incrementAndGet(), "GOODS", null, Map.of("delivery", "LINK"), null))));
        assertThat(foBiz(credentialOrder)).isEqualTo("credential.self.vsmall.2c");
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(events.of(FulfillmentFailed.class))
                        .filteredOn(e -> e.orderNo().equals(credentialOrder))
                        .isNotEmpty()
                        .allSatisfy(e -> assertThat(e.bizCode()).isEqualTo("credential.self.vsmall.2c")));
    }

    // ---------------------------------------------------------------- 售后

    @Test
    @Order(5)
    void aftersaleTakesTheOriginalOrderBizCode() {
        // 同上：故意用与解析规则不同的值，证明售后单取原子单身份而不是按 seller / 履约类型推算
        String biz = "dropship.self.vsmall.2c";
        Seeded o = seed(biz, DeliveryBy.PLATFORM, 2);
        lockAndDeduct(o, 2);
        startFulfillment(o, Instant.now());

        AftersaleView v = buyer.apply(new AftersaleBuyerApi.ApplyAftersaleCommand(
                UUID.randomUUID().toString(),
                o.userId(),
                o.orderNo(),
                AftersaleType.REFUND_ONLY_UNSHIPPED,
                List.of(new ItemApply(o.itemId(), Quantity.of(1), null)),
                List.of(),
                "CHANGED_MIND",
                null,
                List.of(),
                null));
        String no = v.aftersaleNo();
        assertThat(jdbc.sql("SELECT biz_code FROM aftersale_order WHERE aftersale_no = ?")
                        .param(no)
                        .query(String.class)
                        .single())
                .isEqualTo(biz);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(jdbc.sql("SELECT refund_no FROM aftersale_order WHERE aftersale_no = ?")
                                .param(no)
                                .query(String.class)
                                .single())
                        .isNotNull());
        Map<String, Object> r = jdbc.sql("SELECT * FROM aftersale_order WHERE aftersale_no = ?")
                .param(no)
                .query()
                .singleRow();
        tx.executeWithoutResult(s -> publisher.publishEvent(new RefundSucceeded(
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
                "self.vsmall.2c")));
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(jdbc.sql("SELECT status FROM aftersale_order WHERE aftersale_no = ?")
                            .param(no)
                            .query(String.class)
                            .single())
                    .isEqualTo(AftersaleStatus.REFUNDED.name());
            assertThat(events.of(AftersaleCreated.class))
                    .filteredOn(e -> e.aftersaleNo().equals(no))
                    .singleElement()
                    .extracting(AftersaleCreated::bizCode)
                    .isEqualTo(biz);
            assertThat(events.of(AftersaleStatusChanged.class))
                    .filteredOn(e -> e.aftersaleNo().equals(no))
                    .isNotEmpty()
                    .allSatisfy(e -> assertThat(e.bizCode()).isEqualTo(biz));
            assertThat(events.of(AftersaleRefunded.class))
                    .filteredOn(e -> e.aftersaleNo().equals(no))
                    .singleElement()
                    .extracting(AftersaleRefunded::bizCode)
                    .isEqualTo(biz);
        });
    }

    // ---------------------------------------------------------------- A8：其余履约事件（工单、轨迹、退货件）

    /**
     * 上门服务工单（平台 SPI A8，变更 platform-spi #68）：service_work_order 没有 biz_code 列，WorkOrder* 事件取同一子单履约单上的身份
     * （履约不能调交易 api，会成环）。故意用与解析规则不同的值，证明是拷贝而不是推算。
     */
    @Test
    @Order(6)
    void workOrderEventsTakeTheSubOrderBizCode() {
        String biz = "dropship.self.vsmall.2c";
        String orderNo = "OBZW" + IDS.incrementAndGet();
        String parent = "PBZW" + IDS.get();
        long goods = IDS.incrementAndGet();
        lock(orderNo, parent, goods, 1);
        fulfillment.fulfill(command(
                orderNo,
                parent,
                FulfillmentType.PHYSICAL,
                biz,
                List.of(
                        line(goods, "GOODS", null, null, null),
                        line(
                                IDS.incrementAndGet(),
                                "SERVICE",
                                goods,
                                null,
                                new FulfillmentApi.ServiceLineDto("INSTALL", Set.of(), null)))));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(events.of(WorkOrderCreated.class))
                        .filteredOn(e -> e.orderNo().equals(orderNo))
                        .isNotEmpty()
                        .allSatisfy(e -> assertThat(e.bizCode()).isEqualTo(biz)));
    }

    /** 正向轨迹（A8）：首扫 ShipmentPickedUp、异常 LogisticsException、从异常恢复 PackageTrackingRecovered 取发货单上的身份。 */
    @Test
    @Order(7)
    void trackingEventsTakeTheDeliveryBizCode() {
        String biz = "dropship.self.vsmall.2c";
        Seeded o = seed(biz, DeliveryBy.SELLER, 1);
        lockAndDeduct(o, 1);
        startFulfillment(o, Instant.now());
        String deliveryNo = deliveryNos(o.orderNo()).getFirst();
        String tracking = "9400111899224" + String.format("%09d", IDS.incrementAndGet() % 1_000_000_000L);
        sellerFulfillment.shipBySeller(new SellerFulfillmentApi.ShipCommand(
                SELLER,
                deliveryNo,
                1,
                List.of(new SellerFulfillmentApi.ShipPackageInput(
                        "USPS",
                        null,
                        null,
                        tracking,
                        List.of(new SellerFulfillmentApi.PackageLine(o.itemId(), Quantity.of(1))))),
                null,
                1L));
        Instant t0 = Instant.now().minusSeconds(120);
        track(
                tracking,
                new TrackingPoint(t0, "IN_TRANSIT", "in_transit", "In transit", "OAKLAND CA", "94607", false, false));
        // 轨迹事件经事件发布登记异步消费、监听线程并发：几个点背靠背发布时可能乱序处理（恢复点先于异常点处理就不会有
        // PackageTrackingRecovered，异常点仍会推进状态）。逐个等上一个点处理完再发下一个，即承运商按时间先后推送（platform-spi #75）
        awaitPackageTrack(tracking, "PICKED_UP");
        track(
                tracking,
                new TrackingPoint(
                        t0.plusSeconds(30),
                        "EXCEPTION",
                        "failure/delivery_exception",
                        "Delivery Exception",
                        "OAKLAND CA",
                        "94607",
                        false,
                        false));
        awaitPackageTrack(tracking, "EXCEPTION");
        track(
                tracking,
                new TrackingPoint(
                        t0.plusSeconds(60),
                        "IN_TRANSIT",
                        "in_transit",
                        "In transit",
                        "OAKLAND CA",
                        "94607",
                        false,
                        false));
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(events.of(ShipmentPickedUp.class))
                    .filteredOn(e -> e.orderNo().equals(o.orderNo()))
                    .singleElement()
                    .extracting(ShipmentPickedUp::bizCode)
                    .isEqualTo(biz);
            assertThat(events.of(LogisticsException.class))
                    .filteredOn(e -> e.orderNo().equals(o.orderNo()))
                    .singleElement()
                    .extracting(LogisticsException::bizCode)
                    .isEqualTo(biz);
            assertThat(events.of(PackageTrackingRecovered.class))
                    .filteredOn(e -> e.orderNo().equals(o.orderNo()))
                    .singleElement()
                    .extracting(PackageTrackingRecovered::bizCode)
                    .isEqualTo(biz);
        });
    }

    /** 退货件（A8）：预付退货面单的首扫 ReturnShipmentScanned 与签收 ReturnShipmentSigned 取原子单身份。 */
    @Test
    @Order(8)
    void returnShipmentEventsTakeTheOriginalOrderBizCode() {
        String biz = "dropship.self.vsmall.2c";
        Seeded o = seed(biz, DeliveryBy.PLATFORM, 1);
        lockAndDeduct(o, 1);
        startFulfillment(o, Instant.now());
        String aftersaleNo = "AS-A8-" + o.orderNo();
        fulfillment.createReturnLabel(new FulfillmentApi.CreateReturnLabelCommand(
                aftersaleNo,
                o.orderNo(),
                WH,
                List.of(new FulfillmentApi.ReturnLineDto(o.itemId(), Quantity.of(1))),
                false));
        Map<String, Object> pkg = jdbc.sql(
                        "SELECT carrier_code, tracking_no, dest_zip FROM package WHERE biz_no = ? AND direction = 'RETURN'")
                .param(aftersaleNo)
                .query()
                .singleRow();
        String tracking = (String) pkg.get("tracking_no");
        String carrier = (String) pkg.get("carrier_code");
        String zip = (String) pkg.get("dest_zip");
        assertThat(tracking).isNotBlank();
        Instant t0 = Instant.now().minusSeconds(120);
        track(
                carrier,
                tracking,
                new TrackingPoint(t0, "IN_TRANSIT", "in_transit", "In transit", null, null, false, false));
        awaitPackageTrack(tracking, "PICKED_UP");
        track(
                carrier,
                tracking,
                new TrackingPoint(t0.plusSeconds(60), "DELIVERED", "delivered", "Delivered", null, zip, false, false));
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(events.of(ReturnShipmentScanned.class))
                    .filteredOn(e -> e.aftersaleNo().equals(aftersaleNo))
                    .singleElement()
                    .extracting(ReturnShipmentScanned::bizCode)
                    .isEqualTo(biz);
            assertThat(events.of(ReturnShipmentSigned.class))
                    .filteredOn(e -> e.aftersaleNo().equals(aftersaleNo))
                    .singleElement()
                    .extracting(ReturnShipmentSigned::bizCode)
                    .isEqualTo(biz);
        });
    }

    /**
     * A8 加 bizCode 的 35 个履约事件（变更 platform-spi #68）：A8 之前登记、尚未投递的事件仍能消费。夹具 19 种取自 dev 库 EVENT_PUBLICATION
     * 改动前的真实 serialized_event（DelayNoticeSent 的回复令牌、ReturnShipmentSigned 的签收邮编换成占位值）；dev 没有登记过的 16 种
     * （WorkOrderStarted / Completed / Failed / Cancelled / Reassigned / NoShow / ScheduleOverdue、ProviderLicenseExpiring、Voucher* 4 种、
     * CredentialViewed、CredentialPoolLow、PackageRecovered、DelayNoticeResponded）按改动前的字段手写，金额与数量的形状照 dev 真实事件。
     */
    @Test
    @Order(0)
    void a8EventsRegisteredBeforeBizCodeStillDeserialize() throws Exception {
        assertThat(A8_EVENTS).hasSize(35);
        for (String name : A8_EVENTS) {
            @SuppressWarnings("unchecked")
            Class<? extends DomainEvent> type =
                    (Class<? extends DomainEvent>) Class.forName("com.yuanyuan.events.fulfillment." + name);
            assertThat(BizCoded.class).as(name).isAssignableFrom(type);
            String json;
            try (var in = getClass().getResourceAsStream("/events/pre-biz-code/" + name + ".json")) {
                assertThat(in).as(name).isNotNull();
                json = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).strip();
            }
            assertThat(json).as(name).doesNotContain("bizCode");
            DomainEvent legacy = eventSerializer.deserialize(json, type);
            assertThat(legacy.eventId()).as(name).isNotBlank();
            assertThat(((BizCoded) legacy).bizCode()).as(name).isEmpty();

            DomainEvent tagged = eventSerializer.deserialize(
                    json.substring(0, json.length() - 1) + ",\"bizCode\":\"self.vsmall.2c\"}", type);
            assertThat(((BizCoded) tagged).bizCode()).as(name).isEqualTo("self.vsmall.2c");
            DomainEvent roundTrip = eventSerializer.deserialize(
                    eventSerializer.serialize(tagged).toString(), type);
            assertThat(roundTrip).as(name).isEqualTo(tagged);
        }
    }

    /** A8 补 bizCode 的事件（platform-spi #66 清单，#68）。 */
    static final List<String> A8_EVENTS = List.of(
            "WorkOrderCreated",
            "WorkOrderScheduled",
            "WorkOrderDispatched",
            "WorkOrderStarted",
            "WorkOrderCompleted",
            "WorkOrderFailed",
            "WorkOrderCancelled",
            "WorkOrderReassigned",
            "WorkOrderNoShow",
            "WorkOrderScheduleOverdue",
            "WorkOrderVisitUpcoming",
            "ProviderLicenseExpiring",
            "ProviderSuspended",
            "VoucherRedeemed",
            "VoucherRedemptionReversed",
            "VoucherExpiring",
            "VoucherExpired",
            "CredentialViewed",
            "CredentialPoolLow",
            "PackageLost",
            "PackageRecovered",
            "PackageReturnedToSender",
            "PackageTrackingRecovered",
            "LogisticsException",
            "TrackingNotActivated",
            "ShipmentPickedUp",
            "ReturnShipmentScanned",
            "ReturnShipmentSigned",
            "ReturnShipmentException",
            "ReturnToSenderReceived",
            "InterceptResult",
            "ShipmentDelayed",
            "ShipmentCancelRequired",
            "DelayNoticeSent",
            "DelayNoticeResponded");

    /**
     * 买家自寄、没有预付退货面单（平台 SPI A9，变更 platform-spi #69、#72）：经售后提交运单（AftersaleBuyerApi.submitReturnShipment →
     * TrackReturnCommand 带售后单上的原子单身份），退货包裹 order_no 仍记售后单号（#53），package.biz_code 记原子单身份，
     * ReturnShipmentScanned / ReturnShipmentSigned 从包裹取值。故意用与解析规则不同的值，证明是拷贝而不是推算。
     */
    @Test
    @Order(9)
    void buyerSelfShipReturnWithoutLabelCarriesTheOriginalOrderBizCode() {
        String biz = "dropship.self.vsmall.2c";
        Seeded o = seed(biz, DeliveryBy.SELLER, 1);
        lockAndDeduct(o, 1);
        startFulfillment(o, Instant.now());
        String deliveryNo = deliveryNos(o.orderNo()).getFirst();
        String outbound = "9400111899225" + String.format("%09d", IDS.incrementAndGet() % 1_000_000_000L);
        sellerFulfillment.shipBySeller(new SellerFulfillmentApi.ShipCommand(
                SELLER,
                deliveryNo,
                1,
                List.of(new SellerFulfillmentApi.ShipPackageInput(
                        "USPS",
                        null,
                        null,
                        outbound,
                        List.of(new SellerFulfillmentApi.PackageLine(o.itemId(), Quantity.of(1))))),
                null,
                1L));
        assertThat(jdbc.sql("SELECT biz_code FROM package WHERE tracking_no = ?")
                        .param(outbound)
                        .query(String.class)
                        .single())
                .isEqualTo(biz);
        Instant delivered = Instant.now().minusSeconds(300);
        track(
                outbound,
                new TrackingPoint(
                        delivered, "DELIVERED", "delivered", "Delivered", "SAN FRANCISCO CA", "94110", false, false));
        await().atMost(Duration.ofSeconds(30))
                .until(() -> !events.of(OrderDelivered.class).stream()
                        .filter(e -> e.orderNo().equals(o.orderNo()))
                        .toList()
                        .isEmpty());

        AftersaleView v = await().atMost(Duration.ofSeconds(20))
                .ignoreExceptions()
                .until(
                        () -> buyer.apply(new AftersaleBuyerApi.ApplyAftersaleCommand(
                                UUID.randomUUID().toString(),
                                o.userId(),
                                o.orderNo(),
                                AftersaleType.RETURN_REFUND,
                                List.of(new ItemApply(o.itemId(), Quantity.of(1), null)),
                                List.of(),
                                "DEFECTIVE",
                                "broken",
                                List.of("aftersale/x.jpg"),
                                ReturnMethod.BUYER_SELF)),
                        x -> x != null);
        String no = v.aftersaleNo();
        assertThat(v.status()).isEqualTo(AftersaleStatus.WAIT_BUYER_RETURN);
        String tracking = "1ZA9" + String.format("%014d", IDS.incrementAndGet());
        buyer.submitReturnShipment(new AftersaleBuyerApi.SubmitReturnShipmentCommand(
                UUID.randomUUID().toString(), o.userId(), no, "UPS", tracking));
        await().atMost(Duration.ofSeconds(20))
                .until(() -> count("SELECT COUNT(*) FROM package WHERE biz_no = '" + no + "' AND direction = 'RETURN'")
                        == 1);
        Map<String, Object> pkg = jdbc.sql(
                        "SELECT order_no, biz_code, label_url FROM package WHERE biz_no = ? AND direction = 'RETURN'")
                .param(no)
                .query()
                .singleRow();
        assertThat(pkg.get("label_url")).as("没有预付面单").isNull();
        assertThat(pkg.get("order_no")).as("order_no 语义不变（#53）").isEqualTo(no);
        assertThat(pkg.get("biz_code")).isEqualTo(biz);

        Instant t0 = Instant.now().minusSeconds(120);
        track(
                "UPS",
                tracking,
                new TrackingPoint(t0, "IN_TRANSIT", "in_transit", "In transit", null, null, false, false));
        awaitPackageTrack(tracking, "PICKED_UP");
        track(
                "UPS",
                tracking,
                new TrackingPoint(t0.plusSeconds(60), "DELIVERED", "delivered", "Delivered", null, null, false, false));
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(events.of(ReturnShipmentScanned.class))
                    .filteredOn(e -> e.aftersaleNo().equals(no))
                    .singleElement()
                    .extracting(ReturnShipmentScanned::bizCode)
                    .isEqualTo(biz);
            assertThat(events.of(ReturnShipmentSigned.class))
                    .filteredOn(e -> e.aftersaleNo().equals(no))
                    .singleElement()
                    .extracting(ReturnShipmentSigned::bizCode)
                    .isEqualTo(biz);
        });
    }

    /**
     * A9 补 bizCode 的 41 个事件（变更 platform-spi #70、#71、#73、#74）：A9 之前登记、尚未投递的事件仍能消费。夹具 19 种取自 dev 库
     * EVENT_PUBLICATION 改动前的真实 serialized_event（PrivacyRequestCreated 的 emailHash、ReviewInvitationDue 的退订令牌换成占位值）；
     * dev 没有登记过的 22 种按改动前的字段手写，金额与数量的形状照 dev 真实事件。
     */
    @Test
    @Order(0)
    void a9EventsRegisteredBeforeBizCodeStillDeserialize() throws Exception {
        assertThat(A9_EVENTS).hasSize(41);
        for (String name : A9_EVENTS) {
            @SuppressWarnings("unchecked")
            Class<? extends DomainEvent> type =
                    (Class<? extends DomainEvent>) Class.forName("com.yuanyuan.events." + name);
            assertThat(BizCoded.class).as(name).isAssignableFrom(type);
            String json;
            try (var in = getClass().getResourceAsStream("/events/pre-biz-code/" + type.getSimpleName() + ".json")) {
                assertThat(in).as(name).isNotNull();
                json = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).strip();
            }
            assertThat(json).as(name).doesNotContain("bizCode");
            DomainEvent legacy = eventSerializer.deserialize(json, type);
            assertThat(legacy.eventId()).as(name).isNotBlank();
            assertThat(((BizCoded) legacy).bizCode()).as(name).isEmpty();

            DomainEvent tagged = eventSerializer.deserialize(
                    json.substring(0, json.length() - 1) + ",\"bizCode\":\"self.vsmall.2c\"}", type);
            assertThat(((BizCoded) tagged).bizCode()).as(name).isEqualTo("self.vsmall.2c");
            DomainEvent roundTrip = eventSerializer.deserialize(
                    eventSerializer.serialize(tagged).toString(), type);
            assertThat(roundTrip).as(name).isEqualTo(tagged);
        }
    }

    /** A9 补 bizCode 的事件（相对 com.yuanyuan.events；A8 开工复核时 events/ 下其余未实现 BizCoded 的全部事件，platform-spi #70）。 */
    static final List<String> A9_EVENTS = List.of(
            "channel.logistics.ChannelCostAdjustedEvent",
            "channel.logistics.ChannelTrackingEvent",
            "channel.logistics.ChannelVoidResultEvent",
            "channel.open.ChannelTicketEvent",
            "channel.payment.ChannelPaymentEvent",
            "config.ExtDefinitionChanged",
            "inventory.AllocationReallocated",
            "inventory.ReturnRestocked",
            "inventory.StockChanged",
            "inventory.StockLow",
            "inventory.StockValueChanged",
            "product.EntityTagChanged",
            "product.ListingReviewOverdue",
            "product.ListingSubmissionApproved",
            "product.ListingSubmissionRejected",
            "product.OfferChanged",
            "product.PriceApprovalRequested",
            "product.PriceChanged",
            "product.ProductChanged",
            "product.ProductRecallOpened",
            "product.ProductSubmissionReviewed",
            "product.ReviewInvitationDue",
            "product.ReviewPublished",
            "product.ReviewRemoved",
            "promotion.BudgetAlert",
            "promotion.CouponExpiring",
            "promotion.CouponIssued",
            "promotion.CouponReturned",
            "promotion.GiftQuotaExhausted",
            "promotion.PromotionChanged",
            "search.CmsPagePublished",
            "trade.CartItemAdded",
            "trade.CartItemRemoved",
            "trade.OrderAdjustmentRefunded",
            "trade.OrderRecallRefundRequired",
            "trade.PaidAfterClosed",
            "trade.SubmitAborted",
            "user.ConsentChanged",
            "user.PrivacyRequestCreated",
            "user.StockAlertTriggered",
            "user.UserRegistered");

    /** 等运单号对应包裹的轨迹状态推进到 status（上一个轨迹点已处理完），再发下一个点；首个 IN_TRANSIT 点按 TrackProgress.normalize 记为 PICKED_UP。 */
    void awaitPackageTrack(String tracking, String status) {
        await().atMost(Duration.ofSeconds(30))
                .until(() -> count("SELECT COUNT(*) FROM package WHERE tracking_no = '" + tracking
                                + "' AND track_status = '" + status + "'")
                        == 1);
    }

    void track(String tracking, TrackingPoint point) {
        track("USPS", tracking, point);
    }

    void track(String carrier, String tracking, TrackingPoint point) {
        tx.executeWithoutResult(s -> publisher.publishEvent(new ChannelTrackingEvent(
                DomainEvent.newEventId(),
                tracking,
                Instant.now(),
                "easypost",
                "evt-" + tracking + "-" + point.stdStatus() + "-"
                        + point.eventTime().toEpochMilli(),
                null,
                carrier,
                tracking,
                List.of(point),
                0L,
                null)));
    }

    // ---------------------------------------------------------------- 事件格式兼容

    /**
     * 履约与售后事件加 bizCode（变更 platform-spi #34）后，A5 之前登记、尚未投递的事件仍能消费：夹具多数是 dev 库 EVENT_PUBLICATION
     * 里改动前的真实 serialized_event（不含个人信息）；dev 没有登记过的 FulfillmentFailed、DeliveryLabeled、ReshipDeliveryShipped、
     * AftersaleClosed、AftersaleReshipped 按改动前的字段手写。经 Modulith 实际使用的 EventSerializer 反序列化为空串、不抛异常；
     * 新格式往返保留 bizCode（Jackson 选规范构造器，而不是保留的旧签名构造器）。
     */
    @Test
    @Order(0)
    void eventsRegisteredBeforeBizCodeStillDeserialize() throws Exception {
        List<Class<? extends DomainEvent>> types = List.of(
                FulfillmentSucceeded.class,
                FulfillmentFailed.class,
                OrderShipped.class,
                OrderDelivered.class,
                PackageShipped.class,
                PackageDelivered.class,
                DeliveryLabeled.class,
                ReshipDeliveryShipped.class,
                ShippingLabelCharged.class,
                AftersaleCreated.class,
                AftersaleStatusChanged.class,
                AftersaleClosed.class,
                AftersaleRefunded.class,
                AftersaleReshipped.class,
                AftersaleChoiceRequired.class);
        for (Class<? extends DomainEvent> type : types) {
            String json;
            try (var in = getClass().getResourceAsStream("/events/pre-biz-code/" + type.getSimpleName() + ".json")) {
                assertThat(in).as(type.getSimpleName()).isNotNull();
                json = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).strip();
            }
            assertThat(json).as(type.getSimpleName()).doesNotContain("bizCode");
            DomainEvent legacy = eventSerializer.deserialize(json, type);
            assertThat(legacy.eventId()).as(type.getSimpleName()).isNotBlank();
            assertThat(bizCodeOf(legacy)).as(type.getSimpleName()).isEmpty();

            DomainEvent tagged = eventSerializer.deserialize(
                    json.substring(0, json.length() - 1) + ",\"bizCode\":\"self.vsmall.2c\"}", type);
            assertThat(bizCodeOf(tagged)).as(type.getSimpleName()).isEqualTo("self.vsmall.2c");
            DomainEvent roundTrip = eventSerializer.deserialize(
                    eventSerializer.serialize(tagged).toString(), type);
            assertThat(roundTrip).as(type.getSimpleName()).isEqualTo(tagged);
        }
    }

    private static String bizCodeOf(DomainEvent e) {
        return switch (e) {
            case FulfillmentSucceeded x -> x.bizCode();
            case FulfillmentFailed x -> x.bizCode();
            case OrderShipped x -> x.bizCode();
            case OrderDelivered x -> x.bizCode();
            case PackageShipped x -> x.bizCode();
            case PackageDelivered x -> x.bizCode();
            case DeliveryLabeled x -> x.bizCode();
            case ReshipDeliveryShipped x -> x.bizCode();
            case ShippingLabelCharged x -> x.bizCode();
            case AftersaleCreated x -> x.bizCode();
            case AftersaleStatusChanged x -> x.bizCode();
            case AftersaleClosed x -> x.bizCode();
            case AftersaleRefunded x -> x.bizCode();
            case AftersaleReshipped x -> x.bizCode();
            case AftersaleChoiceRequired x -> x.bizCode();
            default -> throw new IllegalArgumentException(e.getClass().getName());
        };
    }

    // ---------------------------------------------------------------- 订单种子（交易表结构）与工具

    record Seeded(String orderNo, String parentOrderNo, long userId, long itemId) {}

    /** 一个子单一行（单价 20.00、税 1.20 / 件），交易表结构直接落库；收件信息与 offer 快照供交易组装建履约单命令。 */
    Seeded seed(String bizCode, DeliveryBy deliveryBy, int qty) {
        String tag = String.valueOf(IDS.incrementAndGet());
        String parent = "PBZ" + tag;
        String orderNo = "OBZ" + tag;
        long userId = IDS.incrementAndGet();
        long itemId = IDS.incrementAndGet();
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        BigDecimal itemAmount = new BigDecimal("20.00").multiply(BigDecimal.valueOf(qty));
        BigDecimal tax = new BigDecimal("1.20").multiply(BigDecimal.valueOf(qty));
        BigDecimal pay = itemAmount.add(tax);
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
                        now,
                        now,
                        "st" + tag,
                        now,
                        now)
                .update();
        String receiver = "{\"name\":\"Ann Buyer\",\"phone\":\"+15125550100\",\"email\":\"biz.buyer@example.test\","
                + "\"line1\":\"1 Main St\",\"line2\":null,\"city\":\"San Francisco\",\"state\":\"CA\",\"zip\":\"94110\","
                + "\"country\":\"US\",\"verified\":true,\"poBox\":false,\"military\":false,\"residential\":true,"
                + "\"normalizedHash\":null}";
        jdbc.sql(
                        "INSERT INTO trade_order (id, order_no, parent_order_no, user_id, seller_id, shop_id, fulfillment_type,"
                                + " split_key, warehouse_id, delivery_by, status, flow_code, order_flow_type, flow_version, stage,"
                                + " stage_entered_at, item_amount, freight_amount, tax_amount, pay_amount, pay_no, paid_at,"
                                + " receiver_snapshot, address_version, promised_ship_by, promised_delivery_to, biz_code,"
                                + " created_at, updated_at) VALUES (?, ?, ?, ?, 1, 1, 'PHYSICAL', 'g', ?, ?, 'WAIT_SHIP',"
                                + " 'BUILTIN_V1', 'PHYSICAL_PLATFORM', 1, 'WAIT_SHIP', ?, ?, 0, ?, ?, ?, ?, ?, 1, ?, ?, ?, ?, ?)")
                .params(
                        IDS.incrementAndGet(),
                        orderNo,
                        parent,
                        userId,
                        WH,
                        deliveryBy.name(),
                        now,
                        itemAmount,
                        tax,
                        pay,
                        "PAY" + tag,
                        now,
                        receiver,
                        now.plusDays(2),
                        LocalDate.now().plusDays(7),
                        bizCode,
                        now,
                        now)
                .update();
        jdbc.sql("INSERT INTO order_item (item_id, order_no, seller_id, product_id, offer_id, item_type, title,"
                        + " product_snapshot, offer_snapshot, unit_price, regular_price, price_source, price_version,"
                        + " quantity, item_amount, discount_amount, tax_amount, pay_amount, after_sale_policy, created_at,"
                        + " updated_at) VALUES (?, ?, 1, ?, ?, 'GOODS', ?, '{}', ?, 20.00, 20.00, 'LIST', 1, ?, ?, 0,"
                        + " ?, ?, ?, ?, ?)")
                .params(
                        itemId,
                        orderNo,
                        PRODUCT,
                        OFFER,
                        "Widget " + tag,
                        "{\"offerId\":" + OFFER + ",\"giftOnly\":false,\"offerVersion\":1,\"weightLb\":0.5}",
                        BigDecimal.valueOf(qty),
                        itemAmount,
                        tax,
                        pay,
                        "{\"returnDays\":30,\"refundOnly\":false,\"freeReturn\":false,\"policyVersion\":\"v1\"}",
                        now,
                        now)
                .update();
        detail(parent, orderNo, itemId, "ITEM_PRICE", itemAmount);
        detail(parent, orderNo, itemId, "TAX", tax);
        return new Seeded(orderNo, parent, userId, itemId);
    }

    void detail(String parent, String orderNo, Long itemId, String type, BigDecimal amount) {
        jdbc.sql(
                        "INSERT INTO order_amount_detail (id, parent_order_no, order_no, item_id, type, amount, bearer, source_id,"
                                + " created_at) VALUES (?, ?, ?, ?, ?, ?, NULL, '', UTC_TIMESTAMP(3))")
                .params(IDS.incrementAndGet(), parent, orderNo, itemId, type, amount)
                .update();
    }

    void lockAndDeduct(Seeded o, int qty) {
        lock(o.orderNo(), o.parentOrderNo(), o.itemId(), qty);
    }

    void lock(String orderNo, String parent, long itemId, int qty) {
        stock.sourceAndLock(new StockApi.SourceAndLockCommand(
                parent,
                SELLER,
                new StockApi.ShipToDto("94110", "CA", "US"),
                List.of(new StockApi.LockLine(
                        orderNo,
                        itemId,
                        "GOODS",
                        null,
                        OFFER,
                        PRODUCT,
                        Quantity.of(qty),
                        Money.usd("20.00"),
                        Set.of(),
                        null))));
        stock.deduct(new StockApi.DeductCommand(orderNo));
    }

    /** 交易支付成功后建履约单的监听（OrderFulfillmentStarter.on(OrderPaid)）：直接调用它，不经事件发布（避免其他模块的监听处理种子订单）。 */
    void startFulfillment(Seeded o, Instant paidAt) {
        try {
            Class<?> type = Class.forName("com.yuanyuan.trade.application.order.OrderFulfillmentStarter");
            Object starter = AopTestUtils.getUltimateTargetObject(ctx.getBean(type));
            var on = type.getDeclaredMethod("on", OrderPaid.class);
            on.setAccessible(true);
            on.invoke(
                    starter,
                    new OrderPaid(
                            DomainEvent.newEventId(),
                            o.orderNo(),
                            Instant.now(),
                            o.parentOrderNo(),
                            1,
                            o.userId(),
                            SELLER,
                            FulfillmentType.PHYSICAL,
                            "PAY" + o.orderNo(),
                            null,
                            Money.usd("0.00"),
                            paidAt,
                            List.of(),
                            List.of(),
                            Money.zero(),
                            Money.zero(),
                            Money.zero(),
                            Money.zero(),
                            Money.zero(),
                            false,
                            false,
                            false,
                            1,
                            false,
                            CooperationMode.SELF,
                            // 事件上的身份与订单行不同：交易取订单行（重投的旧事件为空串），履约以行上的值为准
                            ""));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    FulfillCommand command(
            String orderNo, String parent, FulfillmentType type, String bizCode, List<FulfillmentLineDto> lines) {
        return new FulfillCommand(
                orderNo,
                parent,
                0,
                SELLER,
                IDS.incrementAndGet(),
                type,
                DeliveryBy.PLATFORM,
                lines,
                "biz.buyer@example.test",
                "+15125550100",
                new PostalAddressDto(
                        "Ann Buyer", null, "1 Main St", null, "San Francisco", "CA", "94110", "US", "+15125550100"),
                1,
                Instant.now(),
                null,
                null,
                Map.of(),
                bizCode,
                null,
                null);
    }

    static FulfillmentLineDto line(
            long itemId,
            String itemType,
            Long parentItemId,
            Map<String, Object> config,
            FulfillmentApi.ServiceLineDto service) {
        return new FulfillmentLineDto(
                itemId,
                OFFER,
                PRODUCT,
                itemType,
                parentItemId,
                "Line " + itemId,
                Quantity.of(1),
                Money.usd("20.00"),
                new BigDecimal("0.5"),
                null,
                Map.of(),
                config,
                service);
    }

    List<String> deliveryNos(String orderNo) {
        return jdbc.sql("SELECT delivery_no FROM delivery_order WHERE order_no = ? ORDER BY id")
                .param(orderNo)
                .query(String.class)
                .list();
    }

    String deliveryBiz(String deliveryNo) {
        return jdbc.sql("SELECT biz_code FROM delivery_order WHERE delivery_no = ?")
                .param(deliveryNo)
                .query(String.class)
                .single();
    }

    String foBiz(String orderNo) {
        return jdbc.sql("SELECT biz_code FROM fulfillment_order WHERE order_no = ?")
                .param(orderNo)
                .query(String.class)
                .single();
    }

    long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }
}
