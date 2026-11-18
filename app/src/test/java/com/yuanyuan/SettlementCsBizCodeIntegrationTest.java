package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.config.api.JobOpsApi;
import com.yuanyuan.cs.api.CompensationBearer;
import com.yuanyuan.cs.api.CompensationSource;
import com.yuanyuan.cs.api.CompensationStatus;
import com.yuanyuan.cs.api.CompensationType;
import com.yuanyuan.cs.api.CreateCompensationCommand;
import com.yuanyuan.cs.api.CsCaseInternalApi;
import com.yuanyuan.cs.api.OpsCaseApi;
import com.yuanyuan.cs.api.PayoutMethod;
import com.yuanyuan.events.cs.CaseCreated;
import com.yuanyuan.events.cs.CaseReplied;
import com.yuanyuan.events.cs.CaseResolved;
import com.yuanyuan.events.cs.CaseSlaEscalated;
import com.yuanyuan.events.cs.CompensationApproved;
import com.yuanyuan.events.cs.CompensationPaid;
import com.yuanyuan.events.cs.ComplaintRuled;
import com.yuanyuan.events.fulfillment.ShippingLabelCharged;
import com.yuanyuan.events.payment.PayFlowRecorded;
import com.yuanyuan.settlement.api.InventoryOpeningApi;
import com.yuanyuan.settlement.api.LedgerQueryApi;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.modulith.events.core.EventSerializer;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 平台 SPI 计划 A6（变更 platform-spi #45–#59）：结算凭证 ledger_journal 与客服工单 cs_case 的 biz_code。
 * <ul>
 *   <li>写入：触发凭证的事件带 bizCode 时用事件值；没有时按事件里的订单号经交易 OrderBizCodeQueryApi 查（子单得子单身份、父单得公共祖先）；
 *       与订单无关的凭证（提现、期初估值）留空；工单按关联订单取身份并放进客服事件；赔付 → CompensationPaid.bizCode → 赔付凭证</li>
 *   <li>回填：worker 任务 settlement.biz-code-backfill / cs.biz-code-backfill 经真实手动执行入口跑，只写空串行，重跑不变；
 *       业务号不是订单号的凭证、没有关联订单的工单保持空串</li>
 *   <li>账本日汇总仍借贷平衡；A6 之前登记的客服事件（dev 库真实 serialized_event）反序列化 bizCode 为空串</li>
 * </ul>
 * worker 角色（回填任务只在 worker）；自动调度推迟到 1 小时后，只经手动执行触发。
 */
@SpringBootTest(
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "shop.biz-code-backfill.initial-delay=PT1H",
            "shop.ops.manual-job-poll.interval=PT1S",
            "shop.ops.manual-job-poll.initial-delay=PT1S"
        })
@ActiveProfiles({"worker", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SettlementCsBizCodeIntegrationTest {

    static final String SELF = "self.vsmall.2c";
    static final String VOUCHER = "voucher.self.vsmall.2c";
    static final long BUYER = 7601L;
    static final long AGENT = 101L;
    static final AtomicLong IDS = new AtomicLong(9_600_000L);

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
            return new GenericContainer<>("redis:7.4-alpine")
                    .withCommand("redis-server", "--notify-keyspace-events", "Egx")
                    .withExposedPorts(6379);
        }

        @Bean
        CsEvents csEvents() {
            return new CsEvents();
        }
    }

    static class CsEvents {
        final List<DomainEvent> received = new CopyOnWriteArrayList<>();

        @RecordedAfterCommit
        public void on(CaseCreated e) {
            received.add(e);
        }

        @RecordedAfterCommit
        public void on(CompensationApproved e) {
            received.add(e);
        }

        @RecordedAfterCommit
        public void on(CompensationPaid e) {
            received.add(e);
        }

        <T extends DomainEvent> List<T> of(Class<T> type, String bizNo) {
            return received.stream()
                    .filter(type::isInstance)
                    .map(type::cast)
                    .filter(e -> e.bizNo().equals(bizNo))
                    .toList();
        }
    }

    @Autowired
    JdbcClient jdbc;

    @Autowired
    ApplicationEventPublisher publisher;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    CsEvents events;

    @Autowired
    CsCaseInternalApi internalCases;

    @Autowired
    OpsCaseApi ops;

    @Autowired
    InventoryOpeningApi opening;

    @Autowired
    LedgerQueryApi ledger;

    @Autowired
    JobOpsApi jobs;

    @Autowired
    EventSerializer eventSerializer;

    /** 一笔“实物 + 服务券”的结算：父单 P，子单实物（self）与服务券（voucher），父单身份为公共祖先 self。 */
    final String suffix = Long.toString(Math.abs(UUID.randomUUID().getMostSignificantBits() >> 20));

    final String parent = "P" + suffix;
    final String physical = "S" + suffix + "1";
    final String voucher = "S" + suffix + "2";

    @Test
    @Order(1)
    void newJournalsTakeEventBizCodeOrLookUpTheOrder() {
        order(physical, parent, "PHYSICAL", SELF);
        order(voucher, parent, "VOUCHER", VOUCHER);

        // 收款流水只带父单号 → 父单身份（公共祖先）
        String collect = publish(new PayFlowRecorded(
                DomainEvent.newEventId(),
                "F" + suffix,
                Instant.now(),
                "F" + suffix,
                "COLLECT",
                1,
                Money.usd("30.00"),
                "stripe",
                "ch_" + suffix,
                "txn_" + suffix,
                "PAY" + suffix,
                parent,
                null,
                null,
                null)); // A4 之前登记的旧事件（没有 bizCode）：按父单号查交易
        // 提现与订单无关 → 空串
        String payout = publish(new PayFlowRecorded(
                DomainEvent.newEventId(),
                "PO" + suffix,
                Instant.now(),
                "PO" + suffix,
                "PAYOUT",
                -1,
                Money.usd("10.00"),
                "stripe",
                "po_" + suffix,
                "txn_po_" + suffix,
                null,
                null,
                "PAYOUT",
                "PO" + suffix,
                null)); // 提现与订单无关，支付侧发出的 bizCode 为空
        // 面单费事件不带 bizCode，按子单号查到服务券子单的身份（只验证传递，不代表服务券真的发货）
        String label = publish(new ShippingLabelCharged(
                DomainEvent.newEventId(),
                "PK" + suffix,
                Instant.now(),
                "PK" + suffix,
                voucher,
                null,
                1L,
                "easypost",
                "PURCHASE",
                Money.usd("4.20"),
                null,
                VOUCHER));
        // 事件自带 bizCode 时用事件值，不再查交易
        String paid = publish(new CompensationPaid(
                DomainEvent.newEventId(),
                "CPX" + suffix,
                Instant.now(),
                "CPX" + suffix,
                "GOODWILL",
                "g-" + suffix,
                null,
                null,
                physical,
                BUYER,
                0L,
                "PLATFORM",
                "GOODWILL",
                Money.usd("5.00"),
                "COUPON",
                1L,
                "credential.self.vsmall.2c"));
        // 期初估值（同步接口）与订单无关 → 空串
        opening.postOpeningValuation(Money.usd("100.00"));

        assertThat(journalBizCode(collect)).isEqualTo(SELF);
        assertThat(journalBizCode(payout)).isEmpty();
        assertThat(journalBizCode(label)).isEqualTo(VOUCHER);
        assertThat(journalBizCode(paid)).isEqualTo("credential.self.vsmall.2c");
        assertThat(jdbc.sql("SELECT biz_code FROM ledger_journal WHERE biz_no = 'OPENING-VALUATION'")
                        .query(String.class)
                        .single())
                .isEmpty();
        // 只加列与传递：账本日汇总仍借贷平衡
        assertThatCode(() -> ledger.dailySummary(LocalDate.now(ZoneId.of("America/Los_Angeles"))))
                .doesNotThrowAnyException();
    }

    @Test
    @Order(2)
    void casesAndCsEventsCarryTheOrderIdentityThroughToTheCompensationJournal() {
        order(physical, parent, "PHYSICAL", SELF);
        String caseNo = internalCases.openSystemCase(new CsCaseInternalApi.OpenSystemCaseCommand(
                "RETURN_IN_TRANSIT", "AS" + suffix, physical, "AS" + suffix, BUYER, 1L, null, null));
        assertThat(caseBizCode(caseNo)).isEqualTo(SELF);
        CaseCreated created = await().atMost(Duration.ofSeconds(20))
                .until(() -> events.of(CaseCreated.class, caseNo), l -> !l.isEmpty())
                .getFirst();
        assertThat(created.bizCode()).isEqualTo(SELF);

        // 没有关联订单的工单（访客咨询）留空
        String guest = internalCases.openSystemCase(new CsCaseInternalApi.OpenSystemCaseCommand(
                "NOT_RECEIVED_REVIEW", "X" + suffix, null, null, 0L, 0L, "no order", null));
        assertThat(caseBizCode(guest)).isEmpty();

        // 工单内第 1 级赔付创建即发放：CompensationPaid 带工单订单的身份 → 赔付凭证同一身份
        String comp = ops.createCompensation(new CreateCompensationCommand(
                "a6-" + suffix,
                CompensationSource.GOODWILL,
                null,
                caseNo,
                null,
                0,
                0,
                CompensationBearer.PLATFORM,
                CompensationType.GOODWILL,
                null,
                null,
                Money.usd(new BigDecimal("5.00")),
                PayoutMethod.COUPON,
                "late delivery",
                AGENT));
        assertThat(ops.getCompensation(comp).status()).isEqualTo(CompensationStatus.PAID);
        CompensationPaid paidEvent = await().atMost(Duration.ofSeconds(20))
                .until(() -> events.of(CompensationPaid.class, comp), l -> !l.isEmpty())
                .getFirst();
        assertThat(paidEvent.bizCode()).isEqualTo(SELF);
        assertThat(events.of(CompensationApproved.class, comp))
                .allMatch(e -> e.bizCode().equals(SELF));
        assertThat(await().atMost(Duration.ofSeconds(20))
                        .until(
                                () -> jdbc.sql("SELECT biz_code FROM ledger_journal WHERE biz_type = 'COMPENSATION'"
                                                + " AND biz_no = ?")
                                        .param(comp)
                                        .query(String.class)
                                        .optional(),
                                o -> o.isPresent())
                        .orElseThrow())
                .isEqualTo(SELF);
    }

    @Test
    @Order(3)
    void backfillFillsOnlyOrderRowsAndRerunChangesNothing() {
        order(physical, parent, "PHYSICAL", SELF);
        order(voucher, parent, "VOUCHER", VOUCHER);
        // 新版本上线前旧版本写入的行：biz_code 为空串
        long payJ = legacyJournal("PAY", voucher);
        long feeJ = legacyJournal("FEE", parent);
        long pkJ = legacyJournal("LOGISTICS", "PK-legacy-" + suffix);
        long invJ = legacyJournal("INVENTORY", "ADJ-legacy-" + suffix);
        long childCase = legacyCase(voucher, "", "INQUIRY");
        long parentCase = legacyCase("", parent, "INQUIRY");
        long reportCase = legacyCase("", "", "REPORT");
        long unknownCase = legacyCase("S-unknown-" + suffix, "", "INQUIRY");
        Map<Long, String> casesUpdatedAt = updatedAt(List.of(childCase, parentCase));

        runJob("settlement.biz-code-backfill");
        runJob("cs.biz-code-backfill");

        assertThat(journalBizCodeById(payJ)).isEqualTo(VOUCHER);
        assertThat(journalBizCodeById(feeJ)).isEqualTo(SELF);
        assertThat(journalBizCodeById(pkJ)).isEmpty();
        assertThat(journalBizCodeById(invJ)).isEmpty();
        assertThat(caseBizCodeById(childCase)).isEqualTo(VOUCHER);
        assertThat(caseBizCodeById(parentCase)).isEqualTo(SELF);
        assertThat(caseBizCodeById(reportCase)).isEmpty();
        assertThat(caseBizCodeById(unknownCase)).isEmpty();
        // 回填不是业务变更：不动 version 与 updated_at
        assertThat(updatedAt(List.of(childCase, parentCase))).isEqualTo(casesUpdatedAt);
        assertThat(jdbc.sql("SELECT version FROM cs_case WHERE id = ?")
                        .param(childCase)
                        .query(Integer.class)
                        .single())
                .isZero();

        // 已有值不被覆盖；重跑不改任何行
        jdbc.sql("UPDATE ledger_journal SET biz_code = 'vsmall.2c' WHERE id = ?")
                .param(payJ)
                .update();
        Map<String, Long> before = snapshot();
        runJob("settlement.biz-code-backfill");
        runJob("cs.biz-code-backfill");
        assertThat(snapshot()).isEqualTo(before);
        assertThat(journalBizCodeById(payJ)).isEqualTo("vsmall.2c");
        // 订单相关（业务号是订单号）的凭证与关联了已知订单的工单没有空值
        assertThat(jdbc.sql("SELECT COUNT(*) FROM ledger_journal WHERE biz_code = '' AND biz_no IN (?, ?, ?)")
                        .params(parent, physical, voucher)
                        .query(Long.class)
                        .single())
                .isZero();
    }

    @Test
    @Order(4)
    void csEventsRegisteredBeforeBizCodeStillDeserialize() throws Exception {
        List<Class<? extends DomainEvent>> types = List.of(
                CaseCreated.class,
                CaseReplied.class,
                CaseResolved.class,
                CaseSlaEscalated.class,
                CompensationApproved.class,
                CompensationPaid.class,
                ComplaintRuled.class);
        for (Class<? extends DomainEvent> type : types) {
            String json;
            try (var in = getClass().getResourceAsStream("/events/pre-biz-code/" + type.getSimpleName() + ".json")) {
                assertThat(in).as(type.getSimpleName()).isNotNull();
                json = new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
            }
            assertThat(json).doesNotContain("bizCode");
            DomainEvent legacy = eventSerializer.deserialize(json, type);
            assertThat(legacy.eventId()).as(type.getSimpleName()).isNotBlank();
            assertThat(bizCodeOf(legacy)).as(type.getSimpleName()).isEmpty();

            DomainEvent tagged = eventSerializer.deserialize(
                    json.substring(0, json.length() - 1) + ",\"bizCode\":\"" + SELF + "\"}", type);
            assertThat(bizCodeOf(tagged)).as(type.getSimpleName()).isEqualTo(SELF);
            DomainEvent roundTrip = eventSerializer.deserialize(
                    eventSerializer.serialize(tagged).toString(), type);
            assertThat(roundTrip).as(type.getSimpleName()).isEqualTo(tagged);
        }
    }

    private static String bizCodeOf(DomainEvent e) {
        return switch (e) {
            case CaseCreated x -> x.bizCode();
            case CaseReplied x -> x.bizCode();
            case CaseResolved x -> x.bizCode();
            case CaseSlaEscalated x -> x.bizCode();
            case CompensationApproved x -> x.bizCode();
            case CompensationPaid x -> x.bizCode();
            case ComplaintRuled x -> x.bizCode();
            default -> throw new IllegalArgumentException(e.getClass().getName());
        };
    }

    // ---------------------------------------------------------------- 夹具

    /** 交易子单（只写 OrderBizCodeQueryApi 需要的列；拆单键按子单号区分，避免同父单唯一键冲突；同号已存在时跳过）。 */
    private void order(String orderNo, String parentOrderNo, String fulfillmentType, String bizCode) {
        jdbc.sql("INSERT IGNORE INTO trade_order (id, order_no, parent_order_no, user_id, seller_id, shop_id,"
                        + " fulfillment_type, split_key, status, flow_code, order_flow_type, flow_version, stage,"
                        + " stage_entered_at, item_amount, pay_amount, biz_code, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, 1, 1, ?, ?, 'WAIT_SHIP', 'BUILTIN_V1', 'PHYSICAL_PLATFORM', 1, 'FULFILL',"
                        + " UTC_TIMESTAMP(3), 10.00, 10.00, ?, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .params(IDS.incrementAndGet(), orderNo, parentOrderNo, BUYER, fulfillmentType, orderNo, bizCode)
                .update();
    }

    /** 在事务里发布事件，返回 eventId（凭证 source_event_id）。 */
    private String publish(DomainEvent e) {
        tx.executeWithoutResult(st -> publisher.publishEvent(e));
        return e.eventId();
    }

    private String journalBizCode(String sourceEventId) {
        return await().atMost(Duration.ofSeconds(20))
                .until(
                        () -> jdbc.sql("SELECT biz_code FROM ledger_journal WHERE source_event_id = ?")
                                .param(sourceEventId)
                                .query(String.class)
                                .optional(),
                        o -> o.isPresent())
                .orElseThrow();
    }

    private String journalBizCodeById(long id) {
        return jdbc.sql("SELECT biz_code FROM ledger_journal WHERE id = ?")
                .param(id)
                .query(String.class)
                .single();
    }

    private String caseBizCode(String caseNo) {
        return jdbc.sql("SELECT biz_code FROM cs_case WHERE case_no = ?")
                .param(caseNo)
                .query(String.class)
                .single();
    }

    private String caseBizCodeById(long id) {
        return jdbc.sql("SELECT biz_code FROM cs_case WHERE id = ?")
                .param(id)
                .query(String.class)
                .single();
    }

    private long legacyJournal(String bizType, String bizNo) {
        long id = IDS.incrementAndGet();
        jdbc.sql(
                        "INSERT INTO ledger_journal (id, journal_no, biz_type, biz_no, source_event_id, occurred_at, created_at)"
                                + " VALUES (?, ?, ?, ?, ?, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .params(id, "JNL" + id, bizType, bizNo, "legacy-" + id)
                .update();
        return id;
    }

    private long legacyCase(String orderNo, String parentOrderNo, String type) {
        long id = IDS.incrementAndGet();
        jdbc.sql("INSERT INTO cs_case (id, case_no, request_id, `type`, channel, requester_type, requester_id,"
                        + " parent_order_no, order_no, queue_code, status, subject, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, 'WEB', 'BUYER', ?, ?, ?, 'GENERAL', 'NEW', 'legacy',"
                        + " '2026-11-01 00:00:00.000', '2026-11-01 00:00:00.000')")
                .params(id, "CS" + id, "legacy-" + id, type, BUYER, parentOrderNo, orderNo)
                .update();
        return id;
    }

    private Map<Long, String> updatedAt(List<Long> ids) {
        return ids.stream()
                .collect(Collectors.toMap(
                        id -> id,
                        id -> jdbc.sql("SELECT CAST(updated_at AS CHAR) FROM cs_case WHERE id = ?")
                                .param(id)
                                .query(String.class)
                                .single()));
    }

    /** 两张表各 biz_code 的行数（重跑前后比较）。 */
    private Map<String, Long> snapshot() {
        Map<String, Long> m = new java.util.TreeMap<>();
        jdbc.sql("SELECT CONCAT('J:', biz_code) k, COUNT(*) c FROM ledger_journal GROUP BY biz_code")
                .query((rs, i) -> Map.entry(rs.getString("k"), rs.getLong("c")))
                .list()
                .forEach(e -> m.put(e.getKey(), e.getValue()));
        jdbc.sql("SELECT CONCAT('C:', biz_code) k, COUNT(*) c FROM cs_case GROUP BY biz_code")
                .query((rs, i) -> Map.entry(rs.getString("k"), rs.getLong("c")))
                .list()
                .forEach(e -> m.put(e.getKey(), e.getValue()));
        return m;
    }

    /** 经真实手动执行入口（ManualJobRunner 轮询、真实锁与心跳）跑一次任务，等它结束。 */
    private void runJob(String job) {
        long runId = jobs.requestRun(job, 1L, "A6 test");
        String status = await().atMost(Duration.ofSeconds(60))
                .pollInterval(Duration.ofSeconds(1))
                .until(
                        () -> jdbc.sql("SELECT status FROM job_run WHERE id = ?")
                                .param(runId)
                                .query(String.class)
                                .single(),
                        s -> !s.equals("PENDING") && !s.equals("RUNNING"));
        assertThat(status).as(job).isEqualTo("SUCCEEDED");
    }
}
