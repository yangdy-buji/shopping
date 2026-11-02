package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.cs.api.BuyerCaseApi;
import com.yuanyuan.cs.api.CaseStatus;
import com.yuanyuan.cs.api.CaseSummaryView;
import com.yuanyuan.cs.api.CompensationBearer;
import com.yuanyuan.cs.api.CompensationSource;
import com.yuanyuan.cs.api.CompensationStatus;
import com.yuanyuan.cs.api.CompensationType;
import com.yuanyuan.cs.api.CompensationView;
import com.yuanyuan.cs.api.CreateCompensationCommand;
import com.yuanyuan.cs.api.CsCaseInternalApi;
import com.yuanyuan.cs.api.OpsCaseApi;
import com.yuanyuan.cs.api.PayoutMethod;
import com.yuanyuan.cs.api.Priority;
import com.yuanyuan.events.cs.CaseCreated;
import com.yuanyuan.events.cs.CaseReplied;
import com.yuanyuan.events.cs.CaseResolved;
import com.yuanyuan.events.cs.CompensationApproved;
import com.yuanyuan.events.cs.CompensationPaid;
import com.yuanyuan.promotion.api.BuyerCouponApi;
import com.yuanyuan.promotion.api.CouponStatus;
import com.yuanyuan.promotion.api.PromotionAdminApi;
import com.yuanyuan.settlement.api.LedgerQueryApi;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 迭代 3 切片 5 客服（MySQL + Redis，真实 cs / channel-open / promotion / settlement 实现）：
 * <ul>
 *   <li>外部客服工具入站：/webhooks/support/stub 签名 webhook → 收件箱 → ChannelTicketEvent → 按买家令牌识别买家建 INQUIRY 工单并绑定、
 *       提交后回写工单号（调用记录）；重放 DUPLICATE、错签名与过期时间戳 400；坐席消息记首次响应；关闭会话结案</li>
 *   <li>外部工具侧栏：签名请求返回脱敏侧栏并记审计；无签名 401</li>
 *   <li>工单：站内咨询 → 认领 → 内部备注（不发 CaseReplied）→ 回复（发 CaseReplied）→ 等待买家 → 买家回复恢复 → 结案（CaseResolved）→ 评价；
 *       系统转客服幂等</li>
 *   <li>赔付主链路：客服发起安抚赔付 → 按阈值进入审批（发起人不能审）→ 审批通过 → 营销发赔付券（COMP:赔付单号，面额 = 赔付金额，幂等）→
 *       CompensationPaid → 结算赔付凭证（借 COMPENSATION_EXPENSE、贷 COMPENSATION_COUPON_LIABILITY）；第 3 级双人复核；第 1 级创建即发放；
 *       买家把未用的赔付券改人工打款 → 券作废 → 财务登记不重发 CompensationPaid、不出第二张凭证；人工打款贷 PLATFORM_BANK</li>
 * </ul>
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class CsFlowIntegrationTest {

    static final String SECRET = "support_test_local_only";
    static final long BUYER = 7001L;
    static final long AGENT = 101L;
    static final long LEAD = 102L;
    static final long MANAGER = 103L;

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
            return new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);
        }

        @Bean
        CsEvents csEvents() {
            return new CsEvents();
        }
    }

    static class CsEvents {
        final List<DomainEvent> received = new CopyOnWriteArrayList<>();

        @EventListener
        public void on(CaseCreated e) {
            received.add(e);
        }

        @EventListener
        public void on(CaseReplied e) {
            received.add(e);
        }

        @EventListener
        public void on(CaseResolved e) {
            received.add(e);
        }

        @EventListener
        public void on(CompensationApproved e) {
            received.add(e);
        }

        @EventListener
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

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    CsEvents events;

    @Autowired
    BuyerCaseApi buyerCases;

    @Autowired
    OpsCaseApi ops;

    @Autowired
    CsCaseInternalApi internal;

    @Autowired
    PromotionAdminApi promotions;

    @Autowired
    LedgerQueryApi ledger;

    // ---------------------------------------------------------------- 外部工具入站与侧栏

    @Test
    @Order(1)
    void supportToolWebhookCreatesBoundCaseAndWritesBack() throws Exception {
        String token = buyerCases.contactToken(BUYER, null).token();
        String ticket = "T-" + UUID.randomUUID();
        String created =
                "{\"id\":\"evt-1-" + ticket + "\",\"type\":\"ticket.created\",\"created_at\":\"2026-12-10T10:00:00Z\","
                        + "\"ticket\":{\"id\":\"" + ticket
                        + "\",\"customer_email\":\"buyer@example.test\",\"buyer_token\":\"" + token
                        + "\"}}";
        HttpResponse<String> r = webhook(created, now());
        assertThat(r.statusCode()).isEqualTo(200);
        assertThat(r.body()).contains("PUBLISHED");
        // 重放：收件箱去重
        assertThat(webhook(created, now()).body()).contains("DUPLICATE");
        // 错签名 / 过期时间戳 / 无签名
        assertThat(post("/webhooks/support/stub", created, now(), "deadbeef").statusCode())
                .isEqualTo(400);
        assertThat(webhook(created.replace("evt-1", "evt-x"), now() - 3600).statusCode())
                .isEqualTo(400);
        assertThat(post("/webhooks/support/stub", created, null, null).statusCode())
                .isEqualTo(400);
        assertThat(post("/webhooks/support/unknown", created, now(), null).statusCode())
                .isEqualTo(400);

        String caseNo = await().atMost(Duration.ofSeconds(20)).until(() -> caseOf(ticket), c -> c != null);
        CaseSummaryView s = ops.detail(caseNo).summary();
        assertThat(s.channel().name()).isEqualTo("CHAT");
        assertThat(ops.detail(caseNo).requesterId()).isEqualTo(BUYER);
        // 事件不含明文邮箱：收件箱只存密文，事件只有哈希
        assertThat(jdbc.sql("SELECT payload_enc FROM open_webhook_inbox WHERE channel_event_id = ?")
                        .param("evt-1-" + ticket)
                        .query(String.class)
                        .single())
                .doesNotContain("buyer@example.test");
        // 提交后回写工单号（桩只记录）
        await().atMost(Duration.ofSeconds(10))
                .until(() -> jdbc.sql(
                                        "SELECT COUNT(*) FROM support_tool_call_log WHERE ticket_id = ? AND operation = 'UPDATE_FIELDS'"
                                                + " AND JSON_EXTRACT(fields, '$.caseNo') = ?")
                                .param(ticket)
                                .param(caseNo)
                                .query(Integer.class)
                                .single()
                        > 0);
        // 受理事件：CHAT 渠道（通知侧据此不发受理回执）
        assertThat(events.of(CaseCreated.class, caseNo)).singleElement().satisfies(e -> {
            assertThat(e.channel()).isEqualTo("CHAT");
            assertThat(e.requesterId()).isEqualTo(BUYER);
        });

        // 坐席在外部工具回复：记首次响应，不发站内回复事件
        webhook(
                "{\"id\":\"evt-2-" + ticket + "\",\"type\":\"message.created\",\"ticket\":{\"id\":\"" + ticket
                        + "\"},\"message\":{\"id\":\"m1\",\"from_agent\":true}}",
                now());
        await().atMost(Duration.ofSeconds(20))
                .until(() -> jdbc.sql("SELECT first_responded_at IS NOT NULL FROM cs_case WHERE case_no = ?")
                        .param(caseNo)
                        .query(Boolean.class)
                        .single());
        assertThat(events.of(CaseReplied.class, caseNo)).isEmpty();

        // 外部工具侧栏：签名请求返回工单上下文（脱敏）并记审计；无签名 401
        String sidebarBody = "{\"ticket_id\":\"" + ticket + "\"}";
        HttpResponse<String> sb = post("/api/admin/v1/cs/tool-sidebar/stub", sidebarBody, now(), null);
        assertThat(sb.statusCode()).isEqualTo(200);
        assertThat(sb.body()).contains(caseNo).doesNotContain("buyer@example.test");
        assertThat(post("/api/admin/v1/cs/tool-sidebar/stub", sidebarBody, null, null)
                        .statusCode())
                .isEqualTo(401);
        assertThat(jdbc.sql(
                                "SELECT COUNT(*) FROM operation_log WHERE action = 'cs:sidebar:tool-view' AND target_id = ?")
                        .param(caseNo)
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);

        // 关闭会话：结案 ANSWERED
        webhook(
                "{\"id\":\"evt-3-" + ticket + "\",\"type\":\"ticket.closed\",\"ticket\":{\"id\":\"" + ticket + "\"}}",
                now());
        await().atMost(Duration.ofSeconds(20))
                .until(() -> ops.detail(caseNo).summary().status() == CaseStatus.RESOLVED);
        assertThat(ops.detail(caseNo).resolutionCode()).isEqualTo("ANSWERED");
    }

    // ---------------------------------------------------------------- 工单生命周期

    @Test
    @Order(2)
    void inquiryLifecycleNotesRepliesAndRating() {
        CaseSummaryView c = buyerCases.createInquiry(new BuyerCaseApi.CreateInquiryCommand(
                "req-life", BUYER, "OTHER", null, "Where is my refund?", "Hello"));
        // 幂等
        assertThat(buyerCases
                        .createInquiry(
                                new BuyerCaseApi.CreateInquiryCommand("req-life", BUYER, "OTHER", null, "dup", "dup"))
                        .caseNo())
                .isEqualTo(c.caseNo());
        assertThat(c.slaFirstResponseAt()).isNotNull();
        String no = c.caseNo();
        ops.assign(no, AGENT, AGENT);
        ops.addNote(no, "internal only", "INTERNAL", AGENT);
        assertThat(events.of(CaseReplied.class, no)).isEmpty();
        assertThat(buyerCases.caseDetail(BUYER, no).timeline()).noneMatch(e -> "internal only".equals(e.content()));
        ops.addNote(no, "We are checking", "REQUESTER", AGENT);
        assertThat(events.of(CaseReplied.class, no)).hasSize(1);
        assertThat(ops.detail(no).summary().slaFirstResponseAt()).isNull();

        ops.changeStatus(no, CaseStatus.WAIT_REQUESTER, AGENT);
        buyerCases.addReply("r-1", BUYER, no, "Order was gift", List.of());
        buyerCases.addReply("r-1", BUYER, no, "Order was gift", List.of()); // 幂等
        assertThat(ops.detail(no).summary().status()).isEqualTo(CaseStatus.ASSIGNED);
        assertThat(buyerCases.caseDetail(BUYER, no).timeline().stream()
                        .filter(e -> "Order was gift".equals(e.content()))
                        .count())
                .isEqualTo(1);

        // 别人的工单看不到
        assertThatThrownBy(() -> buyerCases.caseDetail(BUYER + 1, no))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("CS_CASE_NOT_FOUND");

        ops.resolve(no, "ANSWERED", "Refund is on the way", AGENT);
        assertThat(events.of(CaseResolved.class, no)).singleElement().satisfies(e -> {
            assertThat(e.requesterId()).isEqualTo(BUYER);
            assertThat(e.firstResponseSeconds()).isGreaterThanOrEqualTo(0);
        });
        assertThat(buyerCases.caseDetail(BUYER, no).actions()).contains("RATE", "REPLY");
        buyerCases.rate(BUYER, no, 5, "great");
        assertThat(buyerCases.caseDetail(BUYER, no).actions()).doesNotContain("RATE");

        // 系统转客服幂等
        CsCaseInternalApi.OpenSystemCaseCommand sys = new CsCaseInternalApi.OpenSystemCaseCommand(
                "AFTERSALE_ESCALATION", "AS-1", null, "AS-1", BUYER, 1, null, Priority.P2);
        String a = internal.openSystemCase(sys);
        assertThat(internal.openSystemCase(sys)).isEqualTo(a);
        assertThat(ops.detail(a).summary().type().name()).isEqualTo("DISPUTE_LINK");
    }

    // ---------------------------------------------------------------- 赔付主链路

    @Test
    @Order(3)
    void goodwillCompensationApprovedThenCouponIssuedAndPaidEventCarriesLedgerFields() {
        String caseNo = openCase("req-comp");
        // $50 → 第 2 级审批
        String no = ops.createCompensation(goodwill("comp-50", caseNo, "50.00", PayoutMethod.COUPON, AGENT));
        assertThat(ops.createCompensation(goodwill("comp-50", caseNo, "50.00", PayoutMethod.COUPON, AGENT)))
                .isEqualTo(no);
        CompensationView v = ops.getCompensation(no);
        assertThat(v.status()).isEqualTo(CompensationStatus.PENDING_APPROVAL);
        assertThat(v.approvalLevel()).isEqualTo(2);
        assertThat(v.userId()).isEqualTo(BUYER);

        assertThatThrownBy(() -> ops.approveCompensation(no, true, null, 3, AGENT))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("CS_COMPENSATION_APPROVER_INVALID");
        assertThatThrownBy(() -> ops.approveCompensation(no, true, null, 1, LEAD))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("CS_COMPENSATION_LEVEL_EXCEEDED");
        ops.approveCompensation(no, true, "ok", 3, LEAD);

        v = ops.getCompensation(no);
        assertThat(v.status()).isEqualTo(CompensationStatus.PAID);
        assertThat(v.couponId()).isNotNull();
        assertThat(v.approvedBy()).isEqualTo(LEAD);

        // 营销侧：赔付券（COMP:赔付单号）面额 = 赔付金额，可用
        BuyerCouponApi.CouponView coupon = coupon(v.couponId());
        assertThat(coupon.faceValue()).isEqualTo(Money.usd("50.00"));
        assertThat(coupon.status()).isEqualTo(CouponStatus.AVAILABLE);
        assertThat(jdbc.sql("SELECT issue_batch_no FROM coupon WHERE id = ?")
                        .param(v.couponId())
                        .query(String.class)
                        .single())
                .isEqualTo("COMP:" + no);

        assertThat(events.of(CompensationApproved.class, no)).hasSize(1);
        assertThat(events.of(CompensationPaid.class, no)).singleElement().satisfies(e -> {
            // 结算 PostingRules.forCompensation 读取的字段：平台承担 → COMPENSATION_EXPENSE；有 couponId →
            // COMPENSATION_COUPON_LIABILITY
            assertThat(e.bearer()).isEqualTo("PLATFORM");
            assertThat(e.sellerId()).isZero();
            assertThat(e.couponId()).isEqualTo(coupon.couponId());
            assertThat(e.payoutMethod()).isEqualTo("COUPON");
            assertThat(e.amount()).isEqualTo(Money.usd("50.00"));
            assertThat(e.caseNo()).isEqualTo(caseNo);
            assertThat(e.userId()).isEqualTo(BUYER);
            assertThat(e.sourceType()).isEqualTo("GOODWILL");
        });
        // 赔付券幂等：同一赔付单号再发返回同一张券，营销侧只有一张
        assertThat(promotions
                        .issueCompensationCoupon(new PromotionAdminApi.CompensationCouponCommand(
                                no, BUYER, Money.usd("50.00"), null, 365))
                        .couponId())
                .isEqualTo(v.couponId());
        assertThat(jdbc.sql("SELECT COUNT(*) FROM coupon WHERE issue_batch_no = ?")
                        .param("COMP:" + no)
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);
        // 结算记账（切片 4 监听 CompensationPaid）：平台承担 + 赔付券 → 借 COMPENSATION_EXPENSE、贷 COMPENSATION_COUPON_LIABILITY
        await().atMost(Duration.ofSeconds(20))
                .until(() -> !ledger.journalsByBiz("COMPENSATION", no).isEmpty());
        assertThat(ledger.journalsByBiz("COMPENSATION", no))
                .singleElement()
                .satisfies(j -> assertThat(j.postings())
                        .extracting(p -> p.accountCode() + ":" + p.direction() + ":"
                                + p.amount().toPlainString())
                        .containsExactlyInAnyOrder(
                                "COMPENSATION_EXPENSE:" + debit() + ":50.00",
                                "COMPENSATION_COUPON_LIABILITY:" + credit() + ":50.00"));
        // 工单时间线记了赔付（内部）
        assertThat(ops.detail(caseNo).timeline()).anyMatch(e -> "COMPENSATION".equals(e.eventType()));
        assertThat(ops.detail(caseNo).compensations())
                .extracting(CompensationView::compensationNo)
                .contains(no);

        // 买家改人工打款：券作废、PENDING_PAYOUT；财务登记后 PAID，不重发 CompensationPaid
        buyerCases.switchCompensationToManual("sw-1", BUYER, no);
        buyerCases.switchCompensationToManual("sw-1", BUYER, no); // 幂等
        assertThat(ops.getCompensation(no).status()).isEqualTo(CompensationStatus.PENDING_PAYOUT);
        assertThat(coupon(v.couponId()).status()).isEqualTo(CouponStatus.VOIDED);
        ops.registerPayout(no, "WIRE-001", MANAGER);
        assertThat(ops.getCompensation(no).status()).isEqualTo(CompensationStatus.PAID);
        assertThat(events.of(CompensationPaid.class, no)).hasSize(1);
        assertThat(ledger.journalsByBiz("COMPENSATION", no)).hasSize(1);
    }

    @Test
    @Order(4)
    void largeCompensationNeedsTwoDistinctReviewersAndSmallOneIsSelfApproved() {
        String caseNo = openCase("req-comp-3");
        String big = ops.createCompensation(goodwill("comp-250", caseNo, "250.00", PayoutMethod.COUPON, AGENT));
        assertThat(ops.getCompensation(big).approvalLevel()).isEqualTo(3);
        ops.approveCompensation(big, true, null, 3, LEAD);
        assertThat(ops.getCompensation(big).status()).isEqualTo(CompensationStatus.PENDING_APPROVAL);
        assertThat(events.of(CompensationApproved.class, big)).isEmpty();
        assertThatThrownBy(() -> ops.approveCompensation(big, true, null, 3, LEAD))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("CS_COMPENSATION_APPROVER_INVALID");
        ops.approveCompensation(big, true, null, 3, MANAGER);
        assertThat(ops.getCompensation(big).status()).isEqualTo(CompensationStatus.PAID);
        assertThat(ops.getCompensation(big).secondApprovedBy()).isEqualTo(MANAGER);

        // 新买家的 $10 安抚：第 1 级创建即通过并发券
        String small = ops.createCompensation(new CreateCompensationCommand(
                "comp-10",
                CompensationSource.GOODWILL,
                null,
                null,
                null,
                BUYER + 50,
                0,
                CompensationBearer.PLATFORM,
                CompensationType.GOODWILL,
                null,
                null,
                Money.usd("10.00"),
                PayoutMethod.COUPON,
                "sorry",
                AGENT));
        CompensationView sv = ops.getCompensation(small);
        assertThat(sv.approvalLevel()).isEqualTo(1);
        assertThat(sv.status()).isEqualTo(CompensationStatus.PAID);
        assertThat(events.of(CompensationPaid.class, small)).hasSize(1);

        // 人工打款：通过后等财务登记，首次登记发 CompensationPaid，couponId 为空（结算记 PLATFORM_BANK）
        String manual = ops.createCompensation(new CreateCompensationCommand(
                "comp-manual",
                CompensationSource.GOODWILL,
                null,
                null,
                null,
                BUYER + 60,
                0,
                CompensationBearer.PLATFORM,
                CompensationType.GOODWILL,
                null,
                null,
                Money.usd("15.00"),
                PayoutMethod.MANUAL_PAYOUT,
                "refund fee",
                AGENT));
        assertThat(ops.getCompensation(manual).status()).isEqualTo(CompensationStatus.APPROVED);
        assertThat(events.of(CompensationPaid.class, manual)).isEmpty();
        ops.registerPayout(manual, "WIRE-002", MANAGER);
        assertThat(events.of(CompensationPaid.class, manual)).singleElement().satisfies(e -> {
            assertThat(e.couponId()).isNull();
            assertThat(e.payoutMethod()).isEqualTo("MANUAL_PAYOUT");
        });
        await().atMost(Duration.ofSeconds(20))
                .until(() -> !ledger.journalsByBiz("COMPENSATION", manual).isEmpty());
        assertThat(ledger.journalsByBiz("COMPENSATION", manual).getFirst().postings())
                .extracting(p -> p.accountCode() + ":" + p.direction())
                .containsExactlyInAnyOrder("COMPENSATION_EXPENSE:" + debit(), "PLATFORM_BANK:" + credit());

        // 驳回
        String rejected = ops.createCompensation(goodwill("comp-rej", caseNo, "30.00", PayoutMethod.COUPON, AGENT));
        ops.approveCompensation(rejected, false, "not justified", 3, LEAD);
        assertThat(ops.getCompensation(rejected).status()).isEqualTo(CompensationStatus.REJECTED);
        assertThat(ops.listCompensations(new OpsCaseApi.CompensationQuery(
                                CompensationStatus.REJECTED, null, null, BUYER, null, null, null, new PageQuery(1, 10)))
                        .items())
                .extracting(CompensationView::compensationNo)
                .containsExactly(rejected);
    }

    @Test
    @Order(5)
    void transferReopenWithdrawAndGuards() {
        String no = openCase("req-misc");
        ops.transfer(no, "AFTERSALE_REVIEW", "refund question", AGENT);
        assertThat(ops.queue(new OpsCaseApi.CaseQueueQuery(
                                "AFTERSALE_REVIEW", null, null, null, null, no, new PageQuery(1, 10)))
                        .items())
                .extracting(CaseSummaryView::caseNo)
                .containsExactly(no);
        assertThat(ops.detail(no).summary().assigneeId()).isNull();
        assertThatThrownBy(() -> ops.transfer(no, "NOPE", null, AGENT))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("COMMON_INVALID_ARGUMENT");
        // 状态机守护：处理中不能直接关闭；结案与重开走专门接口
        assertThatThrownBy(() -> ops.changeStatus(no, CaseStatus.CLOSED, AGENT))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("CS_CASE_STATE");
        assertThatThrownBy(() -> ops.changeStatus(no, CaseStatus.RESOLVED, AGENT))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("COMMON_INVALID_ARGUMENT");
        ops.changeStatus(no, CaseStatus.ASSIGNED, AGENT);
        ops.changeStatus(no, CaseStatus.WAIT_INTERNAL, AGENT);
        assertThatThrownBy(() -> ops.resolve(no, "WHATEVER", null, AGENT))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("COMMON_INVALID_ARGUMENT");
        ops.resolve(no, "DUPLICATE", null, AGENT);
        ops.reopen(no, "buyer called back", AGENT);
        assertThat(ops.detail(no).summary().status()).isEqualTo(CaseStatus.REOPENED);
        // 关联订单：工单买家名下没有该订单
        assertThatThrownBy(() -> ops.linkOrder(no, "S-NOT-MINE", null, AGENT))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("CS_ORDER_NOT_OWNED");
        ops.linkOrder(no, null, "AS-77", AGENT);
        assertThat(ops.detail(no).summary().aftersaleNo()).isEqualTo("AS-77");

        // 买家结案后回复即重开；撤回走合法迁移到 CLOSED（不发结案邮件事件）
        ops.assign(no, AGENT, AGENT);
        ops.resolve(no, "ANSWERED", "done", AGENT);
        buyerCases.addReply("r-after", BUYER, no, "still broken", List.of());
        assertThat(ops.detail(no).summary().status()).isEqualTo(CaseStatus.REOPENED);
        int resolvedBefore = events.of(CaseResolved.class, no).size();
        buyerCases.withdraw("w-1", BUYER, no);
        buyerCases.withdraw("w-1", BUYER, no);
        assertThat(ops.detail(no).summary().status()).isEqualTo(CaseStatus.CLOSED);
        assertThat(ops.detail(no).resolutionCode()).isEqualTo("WITHDRAWN");
        assertThat(events.of(CaseResolved.class, no)).hasSize(resolvedBefore);
        assertThatThrownBy(() -> buyerCases.addReply("r-closed", BUYER, no, "x", List.of()))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("CS_WINDOW_CLOSED");
        assertThat(buyerCases
                        .listMyCases(BUYER, new BuyerCaseApi.CaseListQuery(List.of(CaseStatus.CLOSED), null, null))
                        .items())
                .extracting(CaseSummaryView::caseNo)
                .contains(no);
        assertThat(ops.listApprovalRules()).isNotEmpty();
        // 投诉与举报随迭代 5
        assertThatThrownBy(() -> buyerCases.createComplaint(null))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("CS_FEATURE_UNAVAILABLE");
        assertThatThrownBy(() -> ops.takedown(no, List.of(), AGENT))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("CS_FEATURE_UNAVAILABLE");
        // 已关闭工单不能发起赔付
        assertThatThrownBy(
                        () -> ops.createCompensation(goodwill("comp-closed", no, "5.00", PayoutMethod.COUPON, AGENT)))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("CS_CASE_STATE");
    }

    // ---------------------------------------------------------------- 工具

    /** 凭证借贷方向：D 借 / C 贷（结算 Posting）。 */
    private static String debit() {
        return "D";
    }

    private static String credit() {
        return "C";
    }

    private String openCase(String requestId) {
        String no = buyerCases
                .createInquiry(new BuyerCaseApi.CreateInquiryCommand(
                        requestId, BUYER, "ORDER_STATUS", null, "Late", "Still waiting"))
                .caseNo();
        ops.assign(no, AGENT, AGENT);
        return no;
    }

    private static CreateCompensationCommand goodwill(
            String requestId, String caseNo, String amount, PayoutMethod method, long operator) {
        return new CreateCompensationCommand(
                requestId,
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
                Money.usd(new BigDecimal(amount)),
                method,
                "late delivery",
                operator);
    }

    private BuyerCouponApi.CouponView coupon(long couponId) {
        return promotions.listCoupons(null, BUYER, null, new PageQuery(1, 100)).items().stream()
                .filter(c -> c.couponId() == couponId)
                .findFirst()
                .orElseThrow();
    }

    private String caseOf(String ticket) {
        return jdbc.sql("SELECT case_no FROM cs_external_binding WHERE provider = 'STUB' AND external_ticket_id = ?")
                .param(ticket)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    private static long now() {
        return Instant.now().getEpochSecond();
    }

    private HttpResponse<String> webhook(String body, long ts) throws Exception {
        return post("/webhooks/support/stub", body, ts, null);
    }

    /** ts 为空时不带签名头；sig 为空时用测试密钥签名。 */
    private HttpResponse<String> post(String path, String body, Long ts, String sig) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (ts != null) {
            String s =
                    sig != null ? sig : Hashes.hmacSha256Hex(SECRET.getBytes(StandardCharsets.UTF_8), ts + "." + body);
            b.header("X-Support-Timestamp", String.valueOf(ts)).header("X-Support-Signature", s);
        }
        return HttpClient.newHttpClient().send(b.build(), HttpResponse.BodyHandlers.ofString());
    }
}
