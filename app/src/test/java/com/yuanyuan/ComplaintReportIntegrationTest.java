package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.messaging.api.ChannelProvider;
import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.OutboundMessage;
import com.yuanyuan.channel.messaging.api.SendReceipt;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.cs.api.BuyerCaseApi;
import com.yuanyuan.cs.api.CaseDetailView;
import com.yuanyuan.cs.api.CaseStatus;
import com.yuanyuan.cs.api.CaseSummaryView;
import com.yuanyuan.cs.api.CompensationSource;
import com.yuanyuan.cs.api.CompensationStatus;
import com.yuanyuan.cs.api.CompensationType;
import com.yuanyuan.cs.api.CompensationView;
import com.yuanyuan.cs.api.ComplaintTarget;
import com.yuanyuan.cs.api.CounterNoticeInput;
import com.yuanyuan.cs.api.CreateCompensationCommand;
import com.yuanyuan.cs.api.NoticeStage;
import com.yuanyuan.cs.api.OpsCaseApi;
import com.yuanyuan.cs.api.ReportNoticeApi;
import com.yuanyuan.cs.api.Ruling;
import com.yuanyuan.events.cs.ComplaintRuled;
import com.yuanyuan.trade.api.BuyerOrderApi;
import com.yuanyuan.trade.api.LineView;
import com.yuanyuan.trade.api.OrderDetailView;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 迭代 5 切片 5D 投诉与举报（MySQL + Redis；cs / product / promotion / notification 为真实实现，只把交易的订单只读接口换成 Mockito 替身，
 * 商家商品以 offer 行直接落库）：
 * <ul>
 *   <li>投诉：订单归属与订单行校验、证据键前缀、同一订单同一原因返回已有工单 → 判定（赔付 COMPLAINT_RULING 第 3 级双人复核后发券、下架
 *       offer → BANNED、ComplaintRuled、结案 COMPENSATED、买家看到裁决理由、同一 requestId 重放、其他 requestId 拒绝）</li>
 *   <li>DMCA：公开表单（要素缺失 400、受理回执、IP_NOTICE + 法律保留）→ 判定 → 下架（已封禁的不记为本通知下架）→ 反通知（要素、等待期默认 12 个工作日）
 *       → 未到期恢复 CS_RESTORE_NOT_DUE → 已起诉只能维持；到期提醒任务；到期恢复只解封本通知下架的 offer（OFF_SHELF）</li>
 *   <li>举报：游客举报 REPORT、违禁 P2、限频 429；隐私：结案 2 年的投诉明细匿名化</li>
 * </ul>
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0", "shop.messaging.routes.email=capture"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ComplaintReportIntegrationTest {

    static final long BUYER = 9101L;
    static final long AGENT = 201L;
    static final long LEAD = 202L;
    static final long MANAGER = 203L;
    static final AtomicLong OFFER_SEQ = new AtomicLong(910_000_000L);

    @TestConfiguration(proxyBeanMethods = false)
    static class Infra {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return new MySQLContainer("mysql:8.4").withDatabaseName("shop");
        }

        @Bean
        @ServiceConnection(name = "redis")
        GenericContainer<?> redis() {
            return new GenericContainer<>("redis:7.4-alpine")
                    .withCommand("redis-server", "--notify-keyspace-events", "Egx")
                    .withExposedPorts(6379);
        }

        @Bean
        CapturingEmail capturingEmail() {
            return new CapturingEmail();
        }

        @Bean
        Rulings rulings() {
            return new Rulings();
        }
    }

    static class Rulings {
        final List<ComplaintRuled> received = new CopyOnWriteArrayList<>();

        @RecordedAfterCommit
        public void on(ComplaintRuled e) {
            received.add(e);
        }
    }

    static class CapturingEmail implements ChannelProvider {
        final List<OutboundMessage> sent = new CopyOnWriteArrayList<>();

        @Override
        public MessageChannel channel() {
            return MessageChannel.EMAIL;
        }

        @Override
        public String code() {
            return "capture";
        }

        @Override
        public Capabilities capabilities() {
            return new Capabilities(true, true);
        }

        @Override
        public SendReceipt send(OutboundMessage message) {
            sent.add(message);
            return new SendReceipt(MessageChannel.EMAIL, "test", "<" + sent.size() + "@test>");
        }

        List<OutboundMessage> to(String to) {
            return sent.stream().filter(m -> m.to().equals(to)).toList();
        }
    }

    @MockitoBean
    BuyerOrderApi orders;

    /** 没有 MinIO：对象存储用替身，断言证据对象的删除（变更 iteration-5 #185）。 */
    @MockitoBean
    com.yuanyuan.common.storage.ObjectStorage storage;

    @LocalServerPort
    int port;

    @Autowired
    BuyerCaseApi buyerCases;

    @Autowired
    OpsCaseApi ops;

    @Autowired
    ReportNoticeApi reports;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    CapturingEmail mail;

    @Autowired
    Rulings rulings;

    @Autowired
    ApplicationContext appContext;

    final JsonMapper json = JsonMapper.builder().build();
    long offerInOrder;
    long offerOther;

    @BeforeAll
    void seed() {
        offerInOrder = offer("ON_SHELF");
        offerOther = offer("ON_SHELF");
    }

    @org.junit.jupiter.api.BeforeEach
    void stubStorage() {
        when(storage.presignGet(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any()))
                .thenAnswer(i -> new com.yuanyuan.common.storage.ObjectStorage.PresignedGet(
                        "https://media.test/" + i.getArgument(0) + "?X-Amz-Signature=x", Instant.now()));
    }

    /** 商家商品行（只填非空列；product_id 指向不存在的产品不影响封禁 / 解封）。 */
    long offer(String status) {
        long id = OFFER_SEQ.incrementAndGet();
        jdbc.sql(
                        "INSERT INTO offer (id, seller_id, shop_id, product_id, seller_sku, sale_mode, fulfillment_type, return_policy,"
                                + " status, created_via, created_at, updated_at) VALUES (?, 1, 1, ?, ?, 'IN_STOCK', 'PHYSICAL',"
                                + " JSON_OBJECT('returnable', true, 'days', 30), ?, 'FORM', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .params(id, id + 1, "SKU-" + id, status)
                .update();
        return id;
    }

    String offerStatus(long id) {
        return jdbc.sql("SELECT status FROM offer WHERE id = ?")
                .param(id)
                .query(String.class)
                .single();
    }

    static String code(Throwable t) {
        return ((BizException) t).code();
    }

    // ---------------------------------------------------------------- 投诉

    @Test
    void complaintRulingCompensatesAfterDualReviewAndTakesTheOfferDown() {
        String orderNo = "O" + UUID.randomUUID().toString().substring(0, 8);
        OrderDetailView order = stubbed(orderNo);
        when(orders.detail(BUYER, orderNo)).thenReturn(order);
        assertThatThrownBy(() -> buyerCases.createComplaint(complaint("c-x", "O-NOT-MINE", offerInOrder, List.of())))
                .extracting(ComplaintReportIntegrationTest::code)
                .isEqualTo("CS_ORDER_NOT_OWNED");
        assertThatThrownBy(() -> buyerCases.createComplaint(complaint("c-y", orderNo, offerOther, List.of())))
                .extracting(ComplaintReportIntegrationTest::code)
                .isEqualTo(CommonError.COMMON_INVALID_ARGUMENT.name());
        assertThatThrownBy(() -> buyerCases.createComplaint(
                        complaint("c-z", orderNo, offerInOrder, List.of("aftersale/2026/1/x.jpg"))))
                .as("证据键必须是本人前缀")
                .extracting(ComplaintReportIntegrationTest::code)
                .isEqualTo(CommonError.COMMON_INVALID_ARGUMENT.name());

        String key = "cs/complaint/" + BUYER + "/" + UUID.randomUUID() + ".jpg";
        CaseSummaryView c = buyerCases.createComplaint(complaint("c-1", orderNo, offerInOrder, List.of(key)));
        assertThat(c.priority().name()).isEqualTo("P2");
        assertThat(buyerCases
                        .createComplaint(complaint("c-2", orderNo, offerInOrder, List.of()))
                        .caseNo())
                .as("同一订单同一原因已有未结投诉时返回已有工单")
                .isEqualTo(c.caseNo());

        CaseDetailView before = ops.detail(c.caseNo());
        assertThat(before.actions()).contains("RULE", "COMPENSATE");
        assertThat(before.complaint().evidenceUrls()).hasSize(1);
        assertThat(before.offerId()).isEqualTo(offerInOrder);

        assertThatThrownBy(() -> ops.ruleComplaint(new OpsCaseApi.RuleComplaintCommand(
                        "rule-bad", c.caseNo(), Ruling.REJECT, "no", List.of(offerInOrder), null, null, AGENT)))
                .extracting(ComplaintReportIntegrationTest::code)
                .isEqualTo(CommonError.COMMON_INVALID_ARGUMENT.name());

        OpsCaseApi.RuleComplaintCommand rule = new OpsCaseApi.RuleComplaintCommand(
                "rule-1",
                c.caseNo(),
                Ruling.SUPPORT_COMPLAINANT,
                "The item was confirmed counterfeit. We removed the listing and compensated you.",
                List.of(offerInOrder),
                new CreateCompensationCommand(
                        null,
                        null,
                        null,
                        null,
                        null,
                        0,
                        0,
                        null,
                        CompensationType.COUNTERFEIT_MULTIPLE,
                        Money.usd("15.00"),
                        new java.math.BigDecimal("2"),
                        null,
                        null,
                        null,
                        AGENT),
                null,
                AGENT);
        ops.ruleComplaint(rule);
        ops.ruleComplaint(rule); // 同一 requestId 重放
        assertThatThrownBy(() -> ops.ruleComplaint(new OpsCaseApi.RuleComplaintCommand(
                        "rule-2", c.caseNo(), Ruling.REJECT, "again", List.of(), null, null, AGENT)))
                .extracting(ComplaintReportIntegrationTest::code)
                .isEqualTo("CS_CASE_STATE");

        assertThat(offerStatus(offerInOrder)).isEqualTo("BANNED");
        CaseDetailView after = ops.detail(c.caseNo());
        assertThat(after.summary().status()).isEqualTo(CaseStatus.RESOLVED);
        assertThat(after.resolutionCode()).isEqualTo("COMPENSATED");
        assertThat(after.complaint().ruling()).isEqualTo(Ruling.SUPPORT_COMPLAINANT);
        assertThat(after.complaint().dispositions()).contains("TAKEDOWN:" + offerInOrder);
        CompensationView comp = after.compensations().getFirst();
        assertThat(comp.sourceType()).isEqualTo(CompensationSource.COMPLAINT_RULING);
        assertThat(comp.sourceNo()).isEqualTo(c.caseNo());
        assertThat(comp.amount()).isEqualTo(Money.usd("30.00"));
        assertThat(comp.approvalLevel()).as("非安抚类型一律双人复核").isEqualTo(3);
        assertThat(comp.status()).isEqualTo(CompensationStatus.PENDING_APPROVAL);
        assertThat(rulings.received.stream().filter(e -> e.caseNo().equals(c.caseNo())))
                .singleElement()
                .satisfies(e -> assertThat(e.dispositions()).hasSize(2));

        ops.approveCompensation(comp.compensationNo(), true, "ok", 3, LEAD);
        ops.approveCompensation(comp.compensationNo(), true, "ok", 3, MANAGER);
        assertThat(ops.getCompensation(comp.compensationNo()).status()).isEqualTo(CompensationStatus.PAID);

        CaseDetailView mine = buyerCases.caseDetail(BUYER, c.caseNo());
        assertThat(mine.complaint().rulingReason()).contains("confirmed counterfeit");
        assertThat(mine.timeline()).anySatisfy(e -> assertThat(e.eventType()).isEqualTo("RULED"));
    }

    OrderDetailView stubbed(String orderNo) {
        OrderDetailView d = mock(OrderDetailView.class);
        LineView l = mock(LineView.class);
        when(l.offerId()).thenReturn(offerInOrder);
        when(d.lines()).thenReturn(List.of(l));
        when(d.sellerId()).thenReturn(1L);
        when(d.parentOrderNo()).thenReturn("P" + orderNo);
        return d;
    }

    static BuyerCaseApi.CreateComplaintCommand complaint(String rid, String orderNo, long offerId, List<String> keys) {
        return new BuyerCaseApi.CreateComplaintCommand(
                rid, BUYER, orderNo, ComplaintTarget.OFFER, offerId, "COUNTERFEIT", "Looks fake", keys);
    }

    // ---------------------------------------------------------------- DMCA

    String dmca(String requestId, String email, long offerId, boolean complete) {
        return "{\"requestId\":\"" + requestId + "\",\"kind\":\"COPYRIGHT\",\"offerIds\":[\"" + offerId + "\"],"
                + "\"infringingUrls\":[\"https://www.example.test/p/item-" + offerId + "\"],"
                + "\"workDescription\":\"Product photos from our catalog, (c) 2025 Example Studio\","
                + "\"name\":\"Ann Rights\",\"email\":\"" + email + "\",\"phone\":\"+1 555 0100\","
                + "\"address\":\"1 Main St, Springfield, IL\",\"goodFaithStatement\":true,"
                + "\"accuracyStatement\":" + complete + ",\"signature\":\"Ann Rights\"}";
    }

    @Test
    void dmcaNoticeTakedownCounterNoticeAndRestore() throws Exception {
        long already = offer("BANNED");
        long target = offer("ON_SHELF");
        Browser b = new Browser("203.0.113.91");
        String email = "rights." + UUID.randomUUID().toString().substring(0, 8) + "@example.test";

        HttpResponse<String> missing = b.post("/api/buyer/v1/cs/reports", dmca("n-0" + email, email, target, false));
        assertThat(missing.statusCode()).as(missing.body()).isEqualTo(400);
        assertThat(body(missing).get("details").get("field").asString()).isEqualTo("accuracyStatement");

        HttpResponse<String> ok = b.post("/api/buyer/v1/cs/reports", dmca("n-1" + email, email, target, true));
        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(200);
        String caseNo = body(ok).get("caseNo").asString();
        assertThat(body(ok).get("caseType").asString()).isEqualTo("IP_NOTICE");
        assertThat(jdbc.sql(
                                "SELECT CONCAT(requester_type, '/', queue_code, '/', legal_hold) FROM cs_case WHERE case_no = ?")
                        .param(caseNo)
                        .query(String.class)
                        .single())
                .isEqualTo("RIGHTS_HOLDER/IP_NOTICE/1");
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(mail.to(email))
                        .anySatisfy(m -> assertThat(m.subject()).contains(caseNo)));

        assertThat(ops.detail(caseNo).actions()).contains("REVIEW_NOTICE").doesNotContain("TAKEDOWN");
        ops.reviewNotice(caseNo, true, null, AGENT);
        ops.takedown(caseNo, List.of(target, already), AGENT);
        assertThat(offerStatus(target)).isEqualTo("BANNED");
        CaseDetailView down = ops.detail(caseNo);
        assertThat(down.notice().stage()).isEqualTo(NoticeStage.SELLER_NOTIFIED);
        assertThat(down.notice().takenDownOfferIds()).as("已封禁的不算本通知下架").containsExactly(target);
        assertThat(down.actions()).contains("COUNTER_NOTICE", "UPHOLD").doesNotContain("RESOLVE", "RESTORE");
        assertThatThrownBy(() -> ops.resolve(caseNo, "ANSWERED", null, AGENT))
                .as("已下架的通知不能通用结案")
                .extracting(ComplaintReportIntegrationTest::code)
                .isEqualTo("CS_CASE_STATE");

        assertThatThrownBy(() -> ops.recordCounterNotice(
                        caseNo,
                        new CounterNoticeInput("mistake", "url", "Bob", "bob@example.test", "1", "addr", false, "Bob"),
                        AGENT))
                .extracting(ComplaintReportIntegrationTest::code)
                .isEqualTo(CommonError.COMMON_INVALID_ARGUMENT.name());
        ops.recordCounterNotice(
                caseNo,
                new CounterNoticeInput(
                        "I have a good faith belief the material was removed by mistake.",
                        "https://www.example.test/p/item-" + target,
                        "Bob Seller",
                        "bob@example.test",
                        "+1 555 0101",
                        "2 Side St, Austin, TX",
                        true,
                        "Bob Seller"),
                AGENT);
        CaseDetailView waiting = ops.detail(caseNo);
        assertThat(waiting.notice().stage()).isEqualTo(NoticeStage.WAITING_PERIOD);
        assertThat(waiting.notice().restoreDueAt()).isAfter(Instant.now().plus(Duration.ofDays(13)));
        assertThat(ops.revealCounterContact(caseNo).email()).isEqualTo("bob@example.test");
        assertThat(jdbc.sql("SELECT counter_notice FROM report_notice WHERE case_no = ?")
                        .param(caseNo)
                        .query(String.class)
                        .single())
                .as("联系方式只存密文")
                .doesNotContain("bob@example.test");
        assertThatThrownBy(() -> ops.restoreOrUphold(caseNo, true, "restore", AGENT))
                .extracting(ComplaintReportIntegrationTest::code)
                .isEqualTo("CS_RESTORE_NOT_DUE");

        // 等待期届满（改截止时间模拟时间流逝）→ 提醒任务只提醒一次 → 恢复只解封本通知下架的 offer
        jdbc.sql("UPDATE report_notice SET restore_due_at = ? WHERE case_no = ?")
                .params(LocalDateTime.now(ZoneOffset.UTC).minusHours(1), caseNo)
                .update();
        Object job = appContext
                .getAutowireCapableBeanFactory()
                .createBean(Class.forName("com.yuanyuan.cs.application.NoticeRestoreDueJob"));
        assertThat(invoke(job, "sweep")).isEqualTo(1);
        assertThat(invoke(job, "sweep")).isEqualTo(0);
        assertThat(ops.detail(caseNo).actions()).contains("RESTORE");
        ops.restoreOrUphold(caseNo, true, "Valid counter-notice; no court action reported.", AGENT);
        assertThat(offerStatus(target)).isEqualTo("OFF_SHELF");
        assertThat(offerStatus(already)).isEqualTo("BANNED");
        CaseDetailView done = ops.detail(caseNo);
        assertThat(done.notice().stage()).isEqualTo(NoticeStage.RESTORED);
        assertThat(done.resolutionCode()).isEqualTo("RESTORED");
        assertThat(done.legalHold()).isTrue();
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(mail.to(email))
                        .extracting(OutboundMessage::subject)
                        .anySatisfy(s -> assertThat(s).startsWith("Counter-notice received"))
                        .anySatisfy(s -> assertThat(s).startsWith("Your report has been closed")));
        assertThat(mail.to(email)).allSatisfy(m -> assertThat(m.textBody()).doesNotContain("bob@example.test"));

        ops.releaseLegalHold(caseNo, "No pending claims", AGENT);
        assertThat(ops.detail(caseNo).legalHold()).isFalse();
    }

    @Test
    void courtActionKeepsTheListingDown() throws Exception {
        long target = offer("OFF_SHELF");
        String email = "court." + UUID.randomUUID().toString().substring(0, 8) + "@example.test";
        HttpResponse<String> ok =
                new Browser("203.0.113.92").post("/api/buyer/v1/cs/reports", dmca("n-c" + email, email, target, true));
        String caseNo = body(ok).get("caseNo").asString();
        ops.reviewNotice(caseNo, true, null, AGENT);
        ops.takedown(caseNo, List.of(), AGENT); // 为空取通知里的商品
        ops.recordCounterNotice(
                caseNo,
                new CounterNoticeInput(
                        "mistake", "https://x.test/p", "Bob", "bob2@example.test", "1", "a", true, "Bob"),
                AGENT);
        ops.markRightsHolderAction(caseNo, "Complaint filed in N.D. Ill.", AGENT);
        jdbc.sql("UPDATE report_notice SET restore_due_at = ? WHERE case_no = ?")
                .params(LocalDateTime.now(ZoneOffset.UTC).minusHours(1), caseNo)
                .update();
        assertThatThrownBy(() -> ops.restoreOrUphold(caseNo, true, "restore", AGENT))
                .extracting(ComplaintReportIntegrationTest::code)
                .isEqualTo("CS_RESTORE_BLOCKED");
        ops.restoreOrUphold(caseNo, false, "Court action pending.", AGENT);
        assertThat(offerStatus(target)).isEqualTo("BANNED");
        assertThat(ops.detail(caseNo).resolutionCode()).isEqualTo("TAKEN_DOWN");
    }

    // ---------------------------------------------------------------- 举报、限频、隐私

    @Test
    void guestReportsAreRateLimitedAndIncompleteReportsAreRejected() throws Exception {
        long target = offer("ON_SHELF");
        Browser b = new Browser("203.0.113.93");
        String email = "reporter." + UUID.randomUUID().toString().substring(0, 8) + "@example.test";
        String report = "\",\"kind\":\"PROHIBITED_ITEM\",\"offerIds\":[\"" + target
                + "\"],\"description\":\"This listing sells a banned item\",\"email\":\"" + email + "\"}";
        HttpResponse<String> first = b.post("/api/buyer/v1/cs/reports", "{\"requestId\":\"r1" + report);
        assertThat(first.statusCode()).as(first.body()).isEqualTo(200);
        String caseNo = body(first).get("caseNo").asString();
        assertThat(jdbc.sql(
                                "SELECT CONCAT(`type`, '/', requester_type, '/', priority, '/', legal_hold) FROM cs_case WHERE case_no = ?")
                        .param(caseNo)
                        .query(String.class)
                        .single())
                .isEqualTo("REPORT/GUEST/P2/0");
        // 判定不属实 → 结案 REJECTED，给举报人发结案邮件（不含其他人的信息）
        ops.reviewNotice(caseNo, false, "We reviewed the listing and found no violation.", AGENT);
        assertThat(ops.detail(caseNo).notice().stage()).isEqualTo(NoticeStage.REJECTED);
        assertThat(ops.detail(caseNo).resolutionCode()).isEqualTo("REJECTED");
        assertThat(offerStatus(target)).isEqualTo("ON_SHELF");

        // 每邮箱每小时 5 次（sys_config web.rate.report.per-subject）
        int limited = 0;
        for (int i = 2; i <= 7; i++) {
            if (b.post("/api/buyer/v1/cs/reports", "{\"requestId\":\"r" + i + report)
                            .statusCode()
                    == 429) {
                limited++;
            }
        }
        assertThat(limited).isGreaterThanOrEqualTo(1);
    }

    @Test
    void takenDownReportsCannotBeClosedOutsideRestoreOrUphold() {
        long target = offer("ON_SHELF");
        ReportNoticeApi.ReportResult r = reports.submit(new ReportNoticeApi.SubmitReportCommand(
                "bw-1",
                BUYER,
                "COUNTERFEIT",
                List.of(target),
                List.of(),
                "Fake",
                null,
                null,
                null,
                null,
                null,
                false,
                false,
                null));
        String caseNo = r.caseNo();
        assertThat(buyerCases.caseDetail(BUYER, caseNo).actions()).contains("WITHDRAW");
        ops.reviewNotice(caseNo, true, null, AGENT);
        ops.takedown(caseNo, List.of(target), AGENT);
        assertThat(buyerCases.caseDetail(BUYER, caseNo).actions()).doesNotContain("WITHDRAW");
        assertThatThrownBy(() -> buyerCases.withdraw("bw-w", BUYER, caseNo))
                .extracting(ComplaintReportIntegrationTest::code)
                .isEqualTo("CS_CASE_STATE");
        assertThat(ops.detail(caseNo).actions()).doesNotContain("WAIT_REQUESTER", "RESOLVE", "CLOSE");
        assertThatThrownBy(() -> ops.changeStatus(caseNo, CaseStatus.WAIT_REQUESTER, AGENT))
                .extracting(ComplaintReportIntegrationTest::code)
                .isEqualTo("CS_CASE_STATE");
        // 举报（非版权）下架后法务可直接恢复：只解封本通知封禁的商品
        ops.restoreOrUphold(caseNo, true, "Seller proved authenticity.", AGENT);
        assertThat(offerStatus(target)).isEqualTo("OFF_SHELF");
        assertThat(ops.detail(caseNo).resolutionCode()).isEqualTo("RESTORED");
    }

    @Test
    void retentionAnonymizesComplaintTextButNotHeldNotices() throws Exception {
        String evidenceKey = "cs/complaint/" + (BUYER + 1) + "/" + UUID.randomUUID() + ".jpg";
        String orderNo = "R" + UUID.randomUUID().toString().substring(0, 8);
        OrderDetailView order = stubbed(orderNo);
        when(orders.detail(BUYER + 1, orderNo)).thenReturn(order);
        CaseSummaryView c = buyerCases.createComplaint(new BuyerCaseApi.CreateComplaintCommand(
                "ret-1",
                BUYER + 1,
                orderNo,
                ComplaintTarget.DELIVERY,
                null,
                "DELIVERY",
                "SECRET-COMPLAINT",
                List.of(evidenceKey)));
        ops.ruleComplaint(new OpsCaseApi.RuleComplaintCommand(
                "ret-rule",
                c.caseNo(),
                Ruling.REJECT,
                "Delivered on time per tracking.",
                List.of(),
                null,
                null,
                AGENT));
        jdbc.sql("UPDATE cs_case SET resolved_at = ? WHERE case_no = ?")
                .params(LocalDateTime.now(ZoneOffset.UTC).minusYears(3), c.caseNo())
                .update();
        Object job = appContext
                .getAutowireCapableBeanFactory()
                .createBean(Class.forName("com.yuanyuan.cs.application.CsRetentionJob"));
        invoke(job, "run");
        assertThat(jdbc.sql("SELECT description FROM complaint WHERE case_no = ?")
                        .param(c.caseNo())
                        .query(String.class)
                        .single())
                .isNotEqualTo("SECRET-COMPLAINT");
        assertThat(jdbc.sql("SELECT ruling FROM complaint WHERE case_no = ?")
                        .param(c.caseNo())
                        .query(String.class)
                        .single())
                .as("裁决结论保留")
                .isEqualTo("REJECT");
        // 证据对象随匿名化删除（事务提交后），键已置空，再跑一轮不重复删除（变更 iteration-5 #185）
        org.mockito.Mockito.verify(storage).delete(evidenceKey);
        invoke(job, "run");
        org.mockito.Mockito.verify(storage, org.mockito.Mockito.times(1)).delete(evidenceKey);

        // 法律保留的工单：不匿名化、不删证据
        String heldKey = "cs/complaint/" + (BUYER + 2) + "/" + UUID.randomUUID() + ".jpg";
        String heldOrder = "H" + UUID.randomUUID().toString().substring(0, 8);
        OrderDetailView held = stubbed(heldOrder);
        when(orders.detail(BUYER + 2, heldOrder)).thenReturn(held);
        CaseSummaryView h = buyerCases.createComplaint(new BuyerCaseApi.CreateComplaintCommand(
                "ret-held",
                BUYER + 2,
                heldOrder,
                ComplaintTarget.DELIVERY,
                null,
                "DELIVERY",
                "HELD-COMPLAINT",
                List.of(heldKey)));
        ops.ruleComplaint(new OpsCaseApi.RuleComplaintCommand(
                "ret-held-rule", h.caseNo(), Ruling.REJECT, "Delivered on time.", List.of(), null, null, AGENT));
        jdbc.sql("UPDATE cs_case SET resolved_at = ?, legal_hold = 1 WHERE case_no = ?")
                .params(LocalDateTime.now(ZoneOffset.UTC).minusYears(3), h.caseNo())
                .update();
        invoke(job, "run");
        org.mockito.Mockito.verify(storage, org.mockito.Mockito.never()).delete(heldKey);
    }

    // ---------------------------------------------------------------- 后台接口经真实 HTTP 与 @RequirePermission（变更 iteration-5
    // #185）

    @Test
    void adminEndpointsEnforcePermissionsOverRealHttp() throws Exception {
        var admin = AftersaleFlowIntegrationTest.AdminClient.login(port, "admin@example.test", "Test-Admin-Password-1");
        var finance = staff(admin, "finance", "5"); // 财务：有赔付权限，没有 cs:complaint
        var agent = staff(admin, "agent", "4"); // 客服：cs:complaint，没有 cs:ip_notice
        var legal = staff(admin, "legal", "29"); // 法务：cs:complaint + cs:ip_notice

        String orderNo = "H" + UUID.randomUUID().toString().substring(0, 8);
        OrderDetailView order = stubbed(orderNo);
        when(orders.detail(BUYER + 3, orderNo)).thenReturn(order);
        String caseNo = buyerCases
                .createComplaint(new BuyerCaseApi.CreateComplaintCommand(
                        "http-1", BUYER + 3, orderNo, ComplaintTarget.DELIVERY, null, "DELIVERY", "Late", List.of()))
                .caseNo();
        String ruling = "/api/admin/v1/cs/cases/" + caseNo + "/ruling";
        String rule = "{\"requestId\":\"http-rule\",\"ruling\":\"REJECT\",\"reason\":\"Delivered on time.\"}";

        // 未登录 401（先取 XSRF Cookie，确认挡下来的是登录而不是 CSRF）
        var anonymous = new AftersaleFlowIntegrationTest.AdminClient(port);
        anonymous.send("GET", "/api/admin/v1/session", null);
        assertThat(anonymous.send("POST", ruling, rule).statusCode()).isEqualTo(401);
        // 没有 cs:complaint：403，裁决未写入、无审计
        HttpResponse<String> denied = finance.send("POST", ruling, rule);
        assertThat(denied.statusCode()).as(denied.body()).isEqualTo(403);
        assertThat(jdbc.sql("SELECT ruling FROM complaint WHERE case_no = ?")
                        .param(caseNo)
                        .query(String.class)
                        .optional())
                .isEmpty();
        assertThat(auditCount("cs:complaint:rule", caseNo)).isZero();
        // 有权限：200，裁决与审计同时写入
        HttpResponse<String> allowed = agent.send("POST", ruling, rule);
        assertThat(allowed.statusCode()).as(allowed.body()).isEqualTo(200);
        assertThat(jdbc.sql("SELECT ruling FROM complaint WHERE case_no = ?")
                        .param(caseNo)
                        .query(String.class)
                        .single())
                .isEqualTo("REJECT");
        assertThat(auditCount("cs:complaint:rule", caseNo)).isEqualTo(1);

        // 侵权通知：只有 cs:complaint 不够（注解放行后按工单类型判定），法务可以
        String email = "http." + UUID.randomUUID().toString().substring(0, 8) + "@example.test";
        Browser b = new Browser("203.0.113.92");
        HttpResponse<String> notice =
                b.post("/api/buyer/v1/cs/reports", dmca("n-h" + email, email, offer("ON_SHELF"), true));
        assertThat(notice.statusCode()).as(notice.body()).isEqualTo(200);
        String noticeNo = body(notice).get("caseNo").asString();
        String review = "/api/admin/v1/cs/cases/" + noticeNo + "/notice/review";
        assertThat(finance.send("POST", review, "{\"complete\":true}").statusCode())
                .isEqualTo(403);
        assertThat(agent.send("POST", review, "{\"complete\":true}").statusCode())
                .isEqualTo(403);
        HttpResponse<String> reviewed = legal.send("POST", review, "{\"complete\":true}");
        assertThat(reviewed.statusCode()).as(reviewed.body()).isEqualTo(200);
        assertThat(auditCount("cs:notice:review", noticeNo)).isEqualTo(1);
        // 查看反通知方联系方式、解除法律保留只给 cs:ip_notice
        assertThat(agent.send(
                                "POST",
                                "/api/admin/v1/cs/cases/" + noticeNo + "/legal-hold/release",
                                "{\"reason\":\"test\"}")
                        .statusCode())
                .isEqualTo(403);
    }

    AftersaleFlowIntegrationTest.AdminClient staff(
            AftersaleFlowIntegrationTest.AdminClient admin, String name, String roleId) throws Exception {
        String email = name + "." + UUID.randomUUID().toString().substring(0, 8) + "@example.test";
        JsonNode created = admin.ok(
                "POST",
                "/api/admin/v1/system/accounts",
                "{\"loginEmail\":\"" + email + "\",\"name\":\"" + name + "\",\"roleIds\":[\"" + roleId + "\"]}");
        return AftersaleFlowIntegrationTest.AdminClient.login(
                port, email, created.get("initialPassword").asString());
    }

    long auditCount(String action, String targetId) {
        return jdbc.sql("SELECT COUNT(*) FROM operation_log WHERE action = ? AND target_id = ?")
                .params(action, targetId)
                .query(Long.class)
                .single();
    }

    // ---------------------------------------------------------------- 工具

    static Object invoke(Object target, String method) throws Exception {
        for (java.lang.reflect.Method m : target.getClass().getDeclaredMethods()) {
            if (m.getName().equals(method) && m.getParameterCount() == 0) {
                m.setAccessible(true);
                return m.invoke(target);
            }
        }
        for (java.lang.reflect.Method m : target.getClass().getSuperclass().getDeclaredMethods()) {
            if (m.getName().equals(method) && m.getParameterCount() == 0) {
                m.setAccessible(true);
                return m.invoke(target);
            }
        }
        throw new AssertionError("no method " + method);
    }

    JsonNode body(HttpResponse<String> r) {
        return json.readTree(r.body());
    }

    class Browser {
        final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();
        final String ip;

        Browser(String ip) {
            this.ip = ip;
        }

        HttpResponse<String> get(String path) throws Exception {
            return http.send(
                    HttpRequest.newBuilder(uri(path))
                            .header("X-Forwarded-For", ip)
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> post(String path, String body) throws Exception {
            if (xsrf() == null) {
                get("/api/buyer/v1/auth/providers");
            }
            return http.send(
                    HttpRequest.newBuilder(uri(path))
                            .header("Content-Type", "application/json")
                            .header("X-Forwarded-For", ip)
                            .header("User-Agent", "Mozilla/5.0 (Macintosh) Chrome/130.0")
                            .header("X-XSRF-TOKEN", xsrf())
                            .POST(HttpRequest.BodyPublishers.ofString(body))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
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
}
