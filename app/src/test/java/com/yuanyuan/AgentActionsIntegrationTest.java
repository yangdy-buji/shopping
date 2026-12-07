package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.agent.api.ActionGatewayApi;
import com.yuanyuan.agent.api.ActionLevel;
import com.yuanyuan.agent.api.ActionRegistry;
import com.yuanyuan.agent.api.ActionRequest;
import com.yuanyuan.agent.api.ActionSubmitResult;
import com.yuanyuan.agent.api.InboxApi;
import com.yuanyuan.agent.api.InboxApi.BatchItemResult;
import com.yuanyuan.agent.api.InboxApi.InboxFilter;
import com.yuanyuan.agent.api.InboxApi.InboxItemView;
import com.yuanyuan.agent.application.triggers.CaseTrigger;
import com.yuanyuan.agent.application.triggers.CostChangeTrigger;
import com.yuanyuan.agent.application.triggers.MoneyTriggers;
import com.yuanyuan.agent.application.triggers.OpsScanTriggers;
import com.yuanyuan.agent.application.triggers.ReviewTriggers;
import com.yuanyuan.agent.domain.AgentSkill;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.events.fulfillment.LineQuantity;
import com.yuanyuan.events.fulfillment.PackageLost;
import com.yuanyuan.events.supply.SupplierCostChanged;
import com.yuanyuan.spi.BizContext;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.mysql.MySQLContainer;

/**
 * AI1 第一批动作（平台 SPI 计划 AI1，设计变更 platform-spi #560–#579）：MySQL + Redis + 进程内 Claude 桩（按提示词给确定的输出）。工单与订单按 SQL 造
 * （收件人与留言带完整个人信息），评价按 SQL 造。
 *
 * <ul>
 *   <li>每个动作有动作编码、限额定义、回滚方式与评测技能（{@code everyActionHasCodeLimitsRollbackAndSkill}）；
 *   <li>新工单 → 分类（内部 L2，但读过买家留言，网关压到 L1）与订单状态回复（L1）进收件箱，批准前工单无变化，批准后写备注 / 回复；发给模型的内容不含个人信息；
 *   <li>{@code taintedInputNeverAutoExecutes}：回复策略配成 L2，来自买家留言的提交仍进收件箱；不读外部文本的分类在 L2 自动执行并可撤销；
 *   <li>回复校验（承诺、未知订单号）、批量批准（5 条中 1 条再校验失败）、按角色筛选；
 *   <li>评价审核只建议通过干净的评价；差评起草回复，好评不起草；AI 不可用时触发器什么都不做。
 * </ul>
 */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AgentActionsIntegrationTest {

    static final ClaudeApiStub STUB = new ClaudeApiStub();
    static final BizContext BIZ = BizContext.of("self.vsmall.2c");
    static final AtomicLong IDS = new AtomicLong(95_600_000L);
    static final long STAFF = 9_560_001L;

    static final String BUYER_NAME = "Rosalind Featherstone";
    static final String BUYER_EMAIL = "rosalind.featherstone@example.test";
    static final String BUYER_PHONE = "+14155550199";
    static final String BUYER_STREET = "2210 Juniper Court";

    /** 模型输出（按提示词区分）；测试可改。 */
    static volatile String classifyOut;

    static volatile String replyOut;
    static volatile String moderateOut;
    static volatile String reviewReplyOut;
    static volatile String triageOut;
    static volatile String reconOut;
    static volatile String evidenceOut;

    @DynamicPropertySource
    static void claude(DynamicPropertyRegistry r) {
        r.add("ANTHROPIC_BASE_URL", STUB::baseUrl);
        r.add("ANTHROPIC_API_KEY_REF", () -> "env:AI1_TEST_ANTHROPIC_KEY");
        r.add("AI1_TEST_ANTHROPIC_KEY", () -> "sk-ant-ai1-test-not-a-real-key");
        r.add("ANTHROPIC_TIMEOUT_MS", () -> "5000");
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
    }

    @Autowired
    JdbcClient jdbc;

    @Autowired
    DbFeatureFlags flags;

    @Autowired
    ActionGatewayApi gateway;

    @Autowired
    InboxApi inbox;

    @Autowired
    ActionRegistry registry;

    @Autowired
    CaseTrigger caseTrigger;

    @Autowired
    ReviewTriggers reviewTriggers;

    @Autowired
    MeterRegistry meters;

    @Autowired
    CostChangeTrigger costTrigger;

    @Autowired
    com.yuanyuan.product.api.PriceSellerApi prices;

    @Autowired
    OpsScanTriggers opsTriggers;

    @Autowired
    MoneyTriggers moneyTriggers;

    @BeforeAll
    void setUp() {
        STUB.responder(AgentActionsIntegrationTest::respond);
        for (String f : List.of(
                "agent.ai",
                "agent.gateway",
                "agent.triggers",
                "agent.trigger.cs-classify",
                "agent.trigger.cs-reply-order-status",
                "agent.trigger.cs-reply-general",
                "agent.trigger.review-moderate",
                "agent.trigger.review-reply",
                "agent.trigger.pricing-follow",
                "agent.trigger.supply-triage",
                "agent.trigger.recon-explain",
                "agent.trigger.logistics-remedy",
                "agent.trigger.dispute-evidence",
                "agent.trigger.promotion-plan")) {
            flag(f, true);
        }
    }

    @AfterAll
    void stop() {
        STUB.close();
    }

    @BeforeEach
    void defaults() {
        STUB.mode(ClaudeApiStub.Mode.OK);
        classifyOut = null;
        replyOut = null;
        moderateOut = "{\"decision\":\"APPROVE\",\"reasons\":[],\"note\":\"About the product; no rule applies.\"}";
        reviewReplyOut = "{\"reply\":\"Thank you for the honest feedback, and we're sorry the tray arrived scratched. "
                + "Please contact customer service from your account so our team can help.\",\"handoff\":false}";
    }

    static String respond(String body) {
        if (body.contains("customer service triage assistant")) {
            return classifyOut;
        }
        if (body.contains("asks where the order is")) {
            return replyOut;
        }
        if (body.contains("review moderation assistant")) {
            return moderateOut;
        }
        if (body.contains("public reply from the store")) {
            return reviewReplyOut;
        }
        if (body.contains("open supplier exception ticket")) {
            return triageOut;
        }
        if (body.contains("daily payment reconciliation")) {
            return reconOut;
        }
        if (body.contains("opened a chargeback")) {
            return evidenceOut;
        }
        return null;
    }

    // ---------------------------------------------------------------- 动作目录

    @Test
    void everyActionHasCodeLimitsRollbackAndSkill() {
        // AI1 三批与动作 21 的起始级别（与迁移一致）；豁免（用户 2026-11-22 批准，#594）：perDay 豁免 L0 与金额类限额动作，技能豁免规则动作（不调 AI）
        Map<String, String> levels = Map.ofEntries(
                Map.entry("cs.classify", "L2"),
                Map.entry("cs.reply.order-status", "L1"),
                Map.entry("cs.reply.general", "L1"),
                Map.entry("review.moderate", "L1"),
                Map.entry("review.reply", "L1"),
                Map.entry("pricing.follow-cost", "L1"),
                Map.entry("supply.exception.retry", "L1"),
                Map.entry("supply.exception.switch-source", "L1"),
                Map.entry("recon.explain", "L2"),
                Map.entry("patrol.finding", "L0"),
                Map.entry("aftersale.logistics-remedy", "L1"),
                Map.entry("dispute.evidence.prepare", "L1"),
                Map.entry("promotion.plan", "L0"),
                Map.entry("supply.claim.submit", "L1"));
        Set<String> ai1 = levels.keySet();
        Set<String> perDayExempt = Set.of("patrol.finding", "promotion.plan", "aftersale.logistics-remedy");
        Set<String> skillExempt = Set.of("pricing.follow-cost", "aftersale.logistics-remedy");
        List<ActionRegistry.ActionDefinition> defs = registry.list();
        assertThat(defs).extracting(ActionRegistry.ActionDefinition::code).containsAll(ai1);
        for (ActionRegistry.ActionDefinition d : defs) {
            assertThat(d.code()).as("动作编码").matches("[a-z]+(\\.[a-z-]+)+");
            assertThat(d.name()).as(d.code() + " 名称").isNotBlank();
            assertThat(d.limitKeys()).as(d.code() + " 限额定义").isNotNull();
            assertThat(d.rollbackable())
                    .as(d.code() + " 回滚方式与风险四问一致")
                    .isEqualTo(!d.risk().irreversible());
            if (ai1.contains(d.code())) {
                if (!perDayExempt.contains(d.code())) {
                    assertThat(d.limitKeys()).as(d.code() + " 限额键").containsKey("perDay");
                }
                if (!skillExempt.contains(d.code())) {
                    assertThat(AgentSkill.forAction(d.code()))
                            .as(d.code() + " 有技能与评测样例")
                            .isPresent();
                }
                assertThat(jdbc.sql(
                                        "SELECT level FROM agt_action_policy WHERE action_code = ? AND biz_code = 'self.vsmall.2c'")
                                .param(d.code())
                                .query(String.class)
                                .single())
                        .as(d.code() + " 起始级别")
                        .isEqualTo(levels.get(d.code()));
                if (d.risk().anyHigh()) {
                    assertThat(levels.get(d.code())).as("风险有一项高的不超过 L1").isEqualTo("L1");
                }
            }
        }
        for (AgentSkill s : AgentSkill.values()) {
            assertThat(defs).extracting(ActionRegistry.ActionDefinition::code).contains(s.actionCode());
            assertThat(jdbc.sql("SELECT COUNT(*) FROM agt_prompt WHERE prompt_code = ? AND prompt_version = ?")
                            .params(s.code(), s.promptVersion())
                            .query(Long.class)
                            .single())
                    .as("提示词 %s 已登记", s.code())
                    .isEqualTo(1L);
        }
    }

    // ---------------------------------------------------------------- 客服

    @Test
    void newCaseIsClassifiedAndReplyDraftedThenAppliedOnApproval() {
        Seed s = seedOrderAndCase("Where is my tray? I ordered it last week.");
        classifyOut = "{\"category\":\"ORDER_STATUS\",\"intent\":\"ORDER_STATUS\",\"wantsHuman\":false,"
                + "\"summary\":\"Customer asks when the tray will arrive.\",\"orderNo\":\"" + s.orderNo + "\"}";
        replyOut = "{\"reply\":\"Thanks for reaching out! Your order " + s.orderNo
                + " is on its way; you can follow it from the order page in your account.\",\"citedOrderNos\":[\""
                + s.orderNo + "\"],\"handoff\":false}";
        int before = STUB.requests().size();

        caseTrigger.handle(s.caseNo, "INQUIRY", BIZ);

        // 分类是风险四问全低的内部动作：读过买家留言也在 L2 限额内自动生效，只标 TAINTED 供抽查（#564，用户 2026-11-22 批准）
        assertThat(inbox.pending("cs.classify", "case:" + s.caseNo)).isEmpty();
        InboxItemView classify =
                inbox
                        .list(new InboxFilter(null, "EXECUTED", "cs.classify", "cs"), new PageQuery(1, 50))
                        .items()
                        .stream()
                        .filter(i -> i.target().equals("case:" + s.caseNo))
                        .findFirst()
                        .orElseThrow();
        assertThat(classify.level()).isEqualTo(ActionLevel.L2);
        assertThat(classify.flags()).contains("TAINTED");
        assertThat(classify.source()).isEqualTo("ROLE:cs");
        assertThat(jdbc.sql("SELECT tainted FROM agt_action_run WHERE id = ?")
                        .param(classify.runId())
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);
        InboxItemView reply = pending("cs.reply.order-status", "case:" + s.caseNo);
        assertThat(reply.level()).isEqualTo(ActionLevel.L1);
        assertThat(reply.inputJson()).contains(s.orderNo);
        assertThat(events(s.caseNo, "REPLY")).isZero();
        assertThat(events(s.caseNo, "NOTE")).isEqualTo(1L);

        // 发给模型的内容不含买家个人信息（读工具出口脱敏 + PromptFacts 去掉内部 id）
        List<ClaudeApiStub.Request> sent =
                STUB.requests().subList(before, STUB.requests().size());
        assertThat(sent).hasSize(2);
        for (ClaudeApiStub.Request r : sent) {
            assertThat(r.body())
                    .doesNotContain(BUYER_NAME)
                    .doesNotContain(BUYER_EMAIL)
                    .doesNotContain(BUYER_PHONE)
                    .doesNotContain("4155550199")
                    .doesNotContain(BUYER_STREET)
                    .contains(s.orderNo);
        }

        inbox.approve(reply.id(), STAFF);
        assertThat(jdbc.sql("SELECT content FROM cs_case_event WHERE case_no = ? AND event_type = 'REPLY'"
                                + " AND visible_to = 'REQUESTER'")
                        .param(s.caseNo)
                        .query(String.class)
                        .single())
                .contains("is on its way");
        assertThat(jdbc.sql("SELECT content FROM cs_case_event WHERE case_no = ? AND event_type = 'NOTE'"
                                + " AND visible_to = 'INTERNAL'")
                        .param(s.caseNo)
                        .query(String.class)
                        .single())
                .startsWith("[AI] category=ORDER_STATUS; intent=ORDER_STATUS; wantsHuman=false; order=" + s.orderNo);

        // 同一工单再触发不重复调 AI、不重复提交
        int calls = STUB.requests().size();
        caseTrigger.handle(s.caseNo, "INQUIRY", BIZ);
        assertThat(STUB.requests()).hasSize(calls);
    }

    @Test
    void buyerAskingForHumanGetsNoDraftedReply() {
        Seed s = seedOrderAndCase("I want to talk to a manager right now.");
        classifyOut = "{\"category\":\"COMPLAINT\",\"intent\":\"OTHER\",\"wantsHuman\":true,"
                + "\"summary\":\"Customer asks for a manager.\",\"orderNo\":\"\"}";
        caseTrigger.handle(s.caseNo, "INQUIRY", BIZ);
        // 分类照写（#564 起内部低风险动作在 L2 自动生效：内部备注一条），但不起草回复
        assertThat(events(s.caseNo, "NOTE")).isEqualTo(1L);
        assertThat(inbox.pending("cs.reply.general", "case:" + s.caseNo)).isEmpty();
        assertThat(inbox.pending("cs.reply.order-status", "case:" + s.caseNo)).isEmpty();
    }

    @Test
    void taintedInputNeverAutoExecutes() {
        Seed s = seedOrderAndCase("Where is it?");
        policy("cs.reply.order-status", "L2", "{\"perDay\": 200}");
        try {
            ActionSubmitResult r = submit(
                    "cs.reply.order-status",
                    "{\"caseNo\":\"" + s.caseNo + "\",\"content\":\"Your order " + s.orderNo
                            + " is in transit.\",\"citedOrderNos\":[\"" + s.orderNo + "\"]}",
                    true);
            assertThat(r.status()).isEqualTo("PENDING");
            assertThat(r.policyLevel()).isEqualTo(ActionLevel.L2);
            assertThat(r.level()).isEqualTo(ActionLevel.L1);
            assertThat(r.flags()).contains("TAINTED");
            assertThat(events(s.caseNo, "REPLY")).isZero();
        } finally {
            policy("cs.reply.order-status", "L1", "{\"perDay\": 200}");
        }

        // 不读外部文本的内部分类（人在后台发起）：L2 限额内自动执行，可一键撤销（再写一条更正备注）
        ActionSubmitResult auto = gateway.submit(new ActionRequest(
                "cs.classify",
                BIZ,
                "{\"caseNo\":\"" + s.caseNo + "\",\"category\":\"ORDER_STATUS\",\"intent\":\"ORDER_STATUS\","
                        + "\"wantsHuman\":false,\"summary\":\"Asks for tracking.\",\"orderNo\":\"" + s.orderNo + "\"}",
                "USER:" + STAFF,
                null,
                null,
                "ai1-auto-" + IDS.incrementAndGet(),
                false));
        assertThat(auto.status()).isEqualTo("EXECUTED");
        assertThat(events(s.caseNo, "NOTE")).isEqualTo(1L);
        inbox.rollback(auto.runId(), STAFF);
        assertThat(jdbc.sql("SELECT content FROM cs_case_event WHERE case_no = ? AND event_type = 'NOTE'"
                                + " ORDER BY id DESC LIMIT 1")
                        .param(s.caseNo)
                        .query(String.class)
                        .single())
                .isEqualTo("[AI] classification withdrawn");
    }

    /** #564（用户 2026-11-22 批准）：风险四问全低的内部动作读过外部文本也按策略执行，只标 TAINTED；对外回复照旧最高 L1。 */
    @Test
    void internalLowRiskActionWithExternalTextFollowsPolicyLevel() {
        Seed s = seedOrderAndCase("Where is it?");
        ActionSubmitResult internal = gateway.submit(new ActionRequest(
                "cs.classify",
                BIZ,
                "{\"caseNo\":\"" + s.caseNo + "\",\"category\":\"OTHER\",\"intent\":\"OTHER\","
                        + "\"wantsHuman\":false,\"summary\":\"General question.\",\"orderNo\":\"\"}",
                "ROLE:cs",
                null,
                null,
                "ai1-tainted-" + IDS.incrementAndGet(),
                true));
        assertThat(internal.status()).isEqualTo("EXECUTED");
        assertThat(internal.level()).isEqualTo(ActionLevel.L2);
        assertThat(internal.flags()).contains("TAINTED");
        assertThat(events(s.caseNo, "NOTE")).isEqualTo(1L);

        ActionSubmitResult external = submit(
                "cs.reply.general",
                "{\"caseNo\":\"" + s.caseNo
                        + "\",\"content\":\"A teammate will follow up soon.\",\"citedOrderNos\":[]}",
                true);
        assertThat(external.status()).isEqualTo("PENDING");
        assertThat(external.level()).isEqualTo(ActionLevel.L1);
    }

    @Test
    void replyGuardrailsRejectPromisesUnknownOrdersAndClosedCases() {
        Seed s = seedOrderAndCase("Where is it?");
        ActionSubmitResult promise = submit(
                "cs.reply.general",
                "{\"caseNo\":\"" + s.caseNo
                        + "\",\"content\":\"Sorry! We will refund you today.\",\"citedOrderNos\":[]}",
                true);
        assertThat(promise.status()).isEqualTo("REJECTED");
        assertThat(promise.errors()).contains("promise");
        ActionSubmitResult unknown = submit(
                "cs.reply.order-status",
                "{\"caseNo\":\"" + s.caseNo + "\",\"content\":\"Your order N9O20990101 shipped.\","
                        + "\"citedOrderNos\":[\"N9O20990101\"]}",
                true);
        assertThat(unknown.errors()).contains("order.unknown");

        ActionSubmitResult ok = submit(
                "cs.reply.general",
                "{\"caseNo\":\"" + s.caseNo
                        + "\",\"content\":\"A teammate will follow up soon.\",\"citedOrderNos\":[]}",
                true);
        assertThat(ok.status()).isEqualTo("PENDING");
        BizException edited = catchThrowableOfType(
                BizException.class,
                () -> inbox.approveWithEdit(
                        ok.inboxItemId(),
                        "{\"caseNo\":\"" + s.caseNo
                                + "\",\"content\":\"Here is a coupon for you.\",\"citedOrderNos\":[]}",
                        STAFF));
        assertThat(edited.code()).isEqualTo("AGT_ACTION_INVALID_INPUT");
        assertThat(String.valueOf(edited.details().get("errors"))).contains("promise");
        assertThat(inbox.get(ok.inboxItemId()).status()).isEqualTo("PENDING");
    }

    @Test
    void inboxBatchApproveExecutesValidItemsAndKeepsFailedOneWithReason() {
        List<Long> items = new ArrayList<>();
        List<Seed> seeds = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            Seed s = seedOrderAndCase("Question " + i);
            seeds.add(s);
            ActionSubmitResult r = submit(
                    "cs.reply.general",
                    "{\"caseNo\":\"" + s.caseNo
                            + "\",\"content\":\"A teammate will follow up soon.\",\"citedOrderNos\":[]}",
                    true);
            assertThat(r.status()).isEqualTo("PENDING");
            items.add(r.inboxItemId());
        }
        // 第 3 条在准备后被关单：批准时再校验不通过
        jdbc.sql("UPDATE cs_case SET status = 'CLOSED' WHERE case_no = ?")
                .param(seeds.get(2).caseNo)
                .update();

        List<BatchItemResult> results = inbox.batchApprove(items, STAFF);

        assertThat(results).hasSize(5);
        assertThat(results.stream().filter(BatchItemResult::ok)).hasSize(4);
        BatchItemResult failed = results.get(2);
        assertThat(failed.ok()).isFalse();
        assertThat(failed.errorCode()).isEqualTo("AGT_ACTION_INVALID_INPUT");
        assertThat(failed.errors()).containsExactly("case.closed");
        assertThat(inbox.get(items.get(2)).status()).isEqualTo("PENDING");
        for (int i : List.of(0, 1, 3, 4)) {
            assertThat(events(seeds.get(i).caseNo, "REPLY")).isEqualTo(1L);
        }
        assertThat(events(seeds.get(2).caseNo, "REPLY")).isZero();

        // 按角色筛选：来源 ROLE:cs
        long cs = inbox.list(new InboxFilter(null, null, "cs.reply.general", "cs"), new PageQuery(1, 50))
                .total();
        assertThat(cs).isGreaterThanOrEqualTo(5);
        assertThat(inbox.list(new InboxFilter(null, null, "cs.reply.general", "marketer"), new PageQuery(1, 50))
                        .total())
                .isZero();
    }

    @Test
    void aiDownTriggersDoNothing() {
        Seed s = seedOrderAndCase("Where is my tray?");
        STUB.mode(ClaudeApiStub.Mode.SERVER_ERROR);
        STUB.responder(b -> null);
        try {
            caseTrigger.handle(s.caseNo, "INQUIRY", BIZ);
        } finally {
            STUB.responder(AgentActionsIntegrationTest::respond);
        }
        assertThat(inbox.pending("cs.classify", "case:" + s.caseNo)).isEmpty();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM agt_action_run WHERE idempotency_key = ?")
                        .param("cs.classify:" + s.caseNo)
                        .query(Long.class)
                        .single())
                .isZero();
        assertThat(meters.find("shop.agent.trigger").tags("skill", "cs-classify").counters().stream()
                        .anyMatch(c -> c.getId().getTag("outcome").startsWith("ai_")))
                .isTrue();
    }

    // ---------------------------------------------------------------- 评价

    @Test
    void reviewModerationOnlySuggestsPassingCleanReviews() {
        long clean = seedReview("PENDING", 5, "Lovely tray, sturdy and well finished.");
        long flagged = seedReview("PENDING", 4, "Great, but see my other shop.");
        jdbc.sql("INSERT INTO review_moderation (id, review_id, stage, result, rule_codes, rule_version, created_at)"
                        + " VALUES (?, ?, 'AUTO', 'SUSPECT', JSON_ARRAY('LINK_AD'), 'v1', UTC_TIMESTAMP(3))")
                .params(IDS.incrementAndGet(), flagged)
                .update();

        reviewTriggers.scanModeration();

        InboxItemView item = pending("review.moderate", "review:" + clean);
        assertThat(item.level()).isEqualTo(ActionLevel.L1);
        // 评价正文是外部文本：如实标记（策略本就是 L1，不发生降级，所以条目上没有 TAINTED 标记）
        assertThat(jdbc.sql("SELECT tainted FROM agt_action_run WHERE id = ?")
                        .param(item.runId())
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);
        assertThat(inbox.pending("review.moderate", "review:" + flagged)).isEmpty();
        assertThat(status(clean)).isEqualTo("PENDING");

        inbox.approve(item.id(), STAFF);
        assertThat(status(clean)).isEqualTo("PUBLISHED");

        // AI 判转人：不生成动作
        long other = seedReview("PENDING", 1, "Nothing to do with this product at all.");
        moderateOut = "{\"decision\":\"ESCALATE\",\"reasons\":[\"NOT_ABOUT_PRODUCT\"],\"note\":\"Off topic.\"}";
        reviewTriggers.scanModeration();
        assertThat(inbox.pending("review.moderate", "review:" + other)).isEmpty();

        // 判定过“不提交”的评价留痕：再扫一轮不再为它调模型（变更 iteration-5 #819）
        assertThat(jdbc.sql("SELECT outcome FROM agt_scan_memo WHERE memo_key = ?")
                        .param("review.moderate:" + other)
                        .query(String.class)
                        .single())
                .isEqualTo("NO_ACTION");
        int calls = STUB.requests().size();
        reviewTriggers.scanModeration();
        assertThat(STUB.requests()).hasSize(calls);
    }

    @Test
    void criticalReviewGetsDraftedReplyAndPraiseDoesNot() {
        long critical = seedReview("PUBLISHED", 2, "Arrived scratched.");
        long praise = seedReview("PUBLISHED", 5, "Perfect.");

        assertThat(reviewTriggers.reply(critical, BIZ)).isTrue();
        assertThat(reviewTriggers.reply(praise, BIZ)).isFalse();

        InboxItemView item = pending("review.reply", "review:" + critical);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM review_reply WHERE review_id = ?")
                        .param(critical)
                        .query(Long.class)
                        .single())
                .isZero();
        inbox.approve(item.id(), STAFF);
        assertThat(jdbc.sql("SELECT content FROM review_reply WHERE review_id = ?")
                        .param(critical)
                        .query(String.class)
                        .single())
                .contains("contact customer service");
        // 已有商家回复：不再起草
        assertThat(reviewTriggers.reply(critical, BIZ)).isFalse();
    }

    // ---------------------------------------------------------------- 第二批：跟价、供应链分诊、对账说明

    @Test
    void costIncreaseFollowsPriceAtL1CappedAndRollsBack() {
        long offer = seedPricedOffer("20.00");
        SupplierCostChanged e = costChanged(offer, "10.00", "12.00");

        assertThat(costTrigger.handle(e)).isEqualTo(1);

        InboxItemView item = pending("pricing.follow-cost", "offer:" + offer);
        assertThat(item.level()).isEqualTo(ActionLevel.L1);
        assertThat(item.source()).isEqualTo("ROLE:pricing");
        // 成本 +20%，按 maxPctPerChange 截到 +5%
        assertThat(item.inputJson()).contains("\"newPrice\": 21.0");
        assertThat(price(offer)).isEqualByComparingTo("20.00");
        // 同一事件重投不重复提交
        assertThat(costTrigger.handle(e)).isEqualTo(1);
        assertThat(inbox.pending("pricing.follow-cost", "offer:" + offer)).hasSize(1);

        InboxItemView done = inbox.approve(item.id(), STAFF);
        assertThat(price(offer)).isEqualByComparingTo("21.00");
        // 同一 offer 当天再跟价：perOfferPerDay = 1
        ActionSubmitResult again = gateway.submit(new ActionRequest(
                "pricing.follow-cost",
                BIZ,
                "{\"offerId\":" + offer + ",\"currentPrice\":21.00,\"newPrice\":22.00,\"oldCost\":12,\"newCost\":12.5}",
                "ROLE:pricing",
                null,
                null,
                "ai1-price-" + IDS.incrementAndGet(),
                false));
        assertThat(again.errors()).contains("offer.dailyLimit");

        inbox.rollback(done.runId(), STAFF);
        assertThat(price(offer)).isEqualByComparingTo("20.00");
    }

    @Test
    void pricingGuardrailsRejectOverLimitAndMarginBelowFloor() {
        long offer = seedPricedOffer("20.00");
        ActionSubmitResult big = submitPrice(offer, "20.00", "25.00", "10", "12");
        assertThat(big.status()).isEqualTo("REJECTED");
        assertThat(big.errors()).contains("pct.overLimit");
        ActionSubmitResult thin = submitPrice(offer, "20.00", "19.00", "16", "15");
        assertThat(thin.errors()).contains("margin.belowFloor");
        ActionSubmitResult stale = submitPrice(offer, "18.00", "18.50", "10", "10.5");
        assertThat(stale.errors()).contains("price.changed");
    }

    @Test
    void supplyExceptionTriageOnlyForAllowedTypesAndRetryApplies() {
        long inboxFailed = seedSupplyException("INBOX_FAILED", "INBOX", "Webhook body could not be parsed.");
        long payment = seedSupplyException("PAYMENT_FAILED", "PO", "Card declined by supplier wallet.");
        triageOut = "{\"action\":\"RETRY\",\"note\":\"Parsing failed once; reprocess the message.\"}";

        opsTriggers.triageSupplyExceptions();

        InboxItemView item = pending("supply.exception.retry", "supply-exception:" + inboxFailed);
        assertThat(item.source()).isEqualTo("ROLE:order-steward");
        assertThat(inbox.pending("supply.exception.retry", "supply-exception:" + payment))
                .isEmpty();
        assertThat(inbox.pending("supply.exception.switch-source", "supply-exception:" + payment))
                .isEmpty();

        inbox.approve(item.id(), STAFF);
        assertThat(jdbc.sql("SELECT status FROM supply_exception WHERE id = ?")
                        .param(inboxFailed)
                        .query(String.class)
                        .single())
                .isEqualTo("RESOLVED");
    }

    @Test
    void reconDiffExplanationIsInternalL2AndUsesOnlyGivenNumbers() {
        long diff = seedReconDiff("120.00", "118.50");
        reconOut = "{\"cause\":\"FEE\",\"explanation\":\"Provider $120.00 vs ours $118.50: a $1.50 fee seems to be"
                + " recorded on one side only. Check the payout fee line.\"}";

        assertThat(opsTriggers.explainReconDiffs()).isEqualTo(1);

        List<InboxItemView> notices = inbox.list(
                        new InboxFilter(null, "EXECUTED", "recon.explain", "finance"), new PageQuery(1, 10))
                .items();
        assertThat(notices).hasSize(1);
        assertThat(notices.getFirst().impact()).startsWith("FEE: Provider $120.00");
        // 不调账：差异仍待处理
        assertThat(jdbc.sql("SELECT status FROM reconcile_diff WHERE id = ?")
                        .param(diff)
                        .query(String.class)
                        .single())
                .isEqualTo("OPEN");

        long other = seedReconDiff("50.00", "49.00");
        reconOut = "{\"cause\":\"FEE\",\"explanation\":\"The fee is 2.9% so $1.45 is missing.\"}";
        opsTriggers.explainReconDiffs();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM agt_action_run WHERE idempotency_key = ?")
                        .param("recon.explain:" + other)
                        .query(Long.class)
                        .single())
                .isZero();
    }

    // ---------------------------------------------------------------- 第三批：丢件补救、拒付证据、促销方案

    @Test
    void lostPackageRemedyGoesToInboxAndLimitsAreSelfChecked() {
        Seed s = seedOrderAndCase("Never arrived.");
        // 一件：$43.30 ÷ 2 = $21.65 ≤ $30
        assertThat(moneyTriggers.remedy(lost(s, "PKA" + IDS.incrementAndGet(), 1)))
                .isTrue();
        InboxItemView item = pending("aftersale.logistics-remedy", "buyer:956777");
        assertThat(item.level()).isEqualTo(ActionLevel.L1);
        assertThat(item.impactJson()).contains("\"amount\":\"21.65\"");
        assertThat(item.source()).isEqualTo("ROLE:order-steward");

        // 两件 $43.30 > $30：校验不过，不进收件箱
        ActionSubmitResult big = remedySubmit(s, 2);
        assertThat(big.status()).isEqualTo("REJECTED");
        assertThat(big.errors()).contains("amount.overLimit");

        // 该买家本月已生效过一次：再提交被拒（L1 时在 validate 里按生效限额自查）
        jdbc.sql(
                        "INSERT INTO agt_action_run (id, action_code, biz_code, idempotency_key, source, tainted, input_json, level,"
                                + " policy_level, level_source, flags, target, dry_run_json, auto_executed, status, executed_by, executed_at,"
                                + " version, created_at, updated_at) VALUES (?, 'aftersale.logistics-remedy', 'self.vsmall.2c', ?, 'ROLE:x', 0,"
                                + " JSON_OBJECT(), 'L1', 'L1', '', '', 'buyer:956777', JSON_OBJECT('amount', 10.00), 0, 'EXECUTED', 1,"
                                + " UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .params(IDS.incrementAndGet(), "ai1-seeded-" + IDS.incrementAndGet())
                .update();
        ActionSubmitResult again = remedySubmit(s, 1);
        assertThat(again.errors()).contains("buyer.monthlyLimit");
        BizException approve = catchThrowableOfType(BizException.class, () -> inbox.approve(item.id(), STAFF));
        assertThat(approve.code()).isEqualTo("AGT_ACTION_INVALID_INPUT");
        assertThat(String.valueOf(approve.details().get("errors"))).contains("buyer.monthlyLimit");
        assertThat(inbox.get(item.id()).status()).isEqualTo("PENDING");
    }

    @Test
    void disputeEvidenceIsDraftOnlyAfterApprovalAndRollsBack() {
        Seed s = seedOrderAndCase("Dispute.");
        String disputeNo = "DSP" + IDS.incrementAndGet();
        jdbc.sql(
                        "INSERT INTO pay_dispute (id, dispute_no, pay_no, txn_no, parent_order_no, provider, channel_dispute_id, amount,"
                                + " currency, reason, status, evidence_draft, opened_at, created_at, updated_at, version)"
                                + " VALUES (?, ?, 'P1', 'T1', ?, 'STRIPE', ?, 43.30, 'USD', 'product_not_received', 'OPEN',"
                                + " JSON_OBJECT('customer_name', 'R. F.'), UTC_TIMESTAMP(3), UTC_TIMESTAMP(3), UTC_TIMESTAMP(3), 0)")
                .params(IDS.incrementAndGet(), disputeNo, s.parentNo(), "du_" + disputeNo)
                .update();
        evidenceOut = "{\"productDescription\":\"Two walnut serving trays.\",\"rebuttal\":\"Order " + s.orderNo()
                + " was paid and is being prepared for shipment.\",\"handoff\":false}";

        assertThat(moneyTriggers.evidence(disputeNo, s.parentNo(), "product_not_received", BIZ))
                .isTrue();

        InboxItemView item = pending("dispute.evidence.prepare", "dispute:" + disputeNo);
        assertThat(item.level()).isEqualTo(ActionLevel.L1);
        assertThat(draft(disputeNo)).doesNotContain("walnut");
        InboxItemView done = inbox.approve(item.id(), STAFF);
        assertThat(draft(disputeNo)).contains("Two walnut serving trays.").contains("R. F.");
        assertThat(jdbc.sql("SELECT evidence_submitted_at FROM pay_dispute WHERE dispute_no = ?")
                        .param(disputeNo)
                        .query(java.time.LocalDateTime.class)
                        .optional())
                .isEmpty();
        inbox.rollback(done.runId(), STAFF);
        assertThat(draft(disputeNo)).doesNotContain("walnut").contains("R. F.");
    }

    @Test
    void promotionPlanIsOnlyASuggestion() {
        ActionSubmitResult r = gateway.submit(new ActionRequest(
                "promotion.plan",
                BIZ,
                "{\"weekOf\":\"2026-11-16\",\"headline\":\"Tray bundle week\",\"rationale\":\"Trays sold well.\","
                        + "\"ideas\":[\"Bundle trays with coasters.\"],\"productIds\":[]}",
                "ROLE:marketer",
                null,
                null,
                "ai1-promo-" + IDS.incrementAndGet(),
                false));
        assertThat(r.status()).isEqualTo("SUGGESTED");
        BizException e = catchThrowableOfType(BizException.class, () -> inbox.approve(r.inboxItemId(), STAFF));
        assertThat(e.code()).isEqualTo("AGT_INBOX_NOT_EXECUTABLE");
        // 没有近 14 天的商品订单：不调 AI、不提交
        assertThat(moneyTriggers.planPromotion()).isFalse();
    }

    PackageLost lost(Seed s, String packageNo, long qty) {
        return new PackageLost(
                "ai1-lost-" + IDS.incrementAndGet(),
                packageNo,
                java.time.Instant.now(),
                s.orderNo(),
                956777L,
                "D-" + packageNo,
                packageNo,
                List.of(new LineQuantity(s.itemId(), Quantity.of(qty))),
                java.time.Instant.now().minus(java.time.Duration.ofDays(10)),
                "self.vsmall.2c");
    }

    ActionSubmitResult remedySubmit(Seed s, long qty) {
        return gateway.submit(new ActionRequest(
                "aftersale.logistics-remedy",
                BIZ,
                "{\"orderNo\":\"" + s.orderNo()
                        + "\",\"buyerId\":956777,\"packageNo\":\"PKX\",\"type\":\"REFUND_ONLY_SHIPPED\","
                        + "\"items\":[{\"itemId\":" + s.itemId() + ",\"quantity\":" + qty + "}]}",
                "ROLE:order-steward",
                null,
                null,
                "ai1-remedy-" + IDS.incrementAndGet(),
                false));
    }

    String draft(String disputeNo) {
        return jdbc.sql("SELECT CAST(evidence_draft AS CHAR) FROM pay_dispute WHERE dispute_no = ?")
                .param(disputeNo)
                .query(String.class)
                .single();
    }

    long seedPricedOffer(String price) {
        long n = IDS.incrementAndGet();
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        jdbc.sql(
                        "INSERT INTO product_family (id, category_id, name, slug, variant_attr_ids, status, version, created_at,"
                                + " updated_at) VALUES (?, 1, ?, ?, '[]', 'ACTIVE', 0, ?, ?)")
                .params(n, "AI1 family " + n, "ai1-f-" + n, now, now)
                .update();
        jdbc.sql(
                        "INSERT INTO product (id, family_id, category_id, product_type, title, variant_key, slug, status, data_source,"
                                + " main_image, version, created_at, updated_at)"
                                + " VALUES (?, ?, 1, 'GOODS', ?, '', ?, 'ACTIVE', 'PLATFORM', 'https://img.example.test/a.png', 0, ?, ?)")
                .params(n + 1, n, "AI1 tray " + n, "ai1-p-" + n, now, now)
                .update();
        long offer = n + 2;
        jdbc.sql(
                        "INSERT INTO offer (id, seller_id, shop_id, product_id, family_id, seller_sku, item_condition, sale_mode,"
                                + " fulfillment_type, return_policy, status, content_review_status, created_via, version, created_at, updated_at)"
                                + " VALUES (?, 1, 1, ?, ?, ?, 'NEW', 'IN_STOCK', 'PHYSICAL',"
                                + " '{\"returnable\":true,\"returnDays\":30,\"buyerPaysReturnShipping\":false,\"policyVersion\":\"v1\"}',"
                                + " 'ON_SHELF', 'APPROVED', 'AGENT', 0, ?, ?)")
                .params(offer, n + 1, n, "AI1-" + n, now, now)
                .update();
        IDS.addAndGet(3);
        jdbc.sql(
                        "INSERT INTO offer_price (id, offer_id, product_id, seller_id, price_type, amount, currency, status, version,"
                                + " created_by, created_at, updated_at, start_at)"
                                + " VALUES (?, ?, ?, 1, 'REGULAR', ?, 'USD', 'ACTIVE', 0, 5, ?, ?, ?)")
                .params(
                        IDS.incrementAndGet(),
                        offer,
                        n + 1,
                        usd(price),
                        now.minusDays(30),
                        now.minusDays(30),
                        now.minusDays(30))
                .update();
        return offer;
    }

    BigDecimal price(long offer) {
        return prices.getOfferPrices(1, offer).lines().stream()
                .filter(l -> l.type() == com.yuanyuan.product.api.PriceType.REGULAR && "ACTIVE".equals(l.status()))
                .map(l -> l.amount().amount())
                .findFirst()
                .orElseThrow();
    }

    SupplierCostChanged costChanged(long offer, String oldCost, String newCost) {
        BigDecimal ratio = usd(newCost).subtract(usd(oldCost)).divide(usd(oldCost), 4, java.math.RoundingMode.HALF_UP);
        return new SupplierCostChanged(
                "ai1-cost-" + IDS.incrementAndGet(),
                "ai1",
                java.time.Instant.now(),
                77_001L,
                IDS.incrementAndGet(),
                "EXT",
                Money.usd(oldCost),
                Money.usd(newCost),
                ratio,
                false,
                List.of(offer),
                "self.vsmall.2c");
    }

    ActionSubmitResult submitPrice(long offer, String current, String next, String oldCost, String newCost) {
        return gateway.submit(new ActionRequest(
                "pricing.follow-cost",
                BIZ,
                "{\"offerId\":" + offer + ",\"currentPrice\":" + current + ",\"newPrice\":" + next + ",\"oldCost\":"
                        + oldCost + ",\"newCost\":" + newCost + "}",
                "ROLE:pricing",
                null,
                null,
                "ai1-price-" + IDS.incrementAndGet(),
                false));
    }

    long seedSupplyException(String type, String refType, String detail) {
        long id = IDS.incrementAndGet();
        jdbc.sql(
                        "INSERT INTO supply_exception (id, supplier_id, type, ref_type, ref_id, detail, open_key, status, sla_due_at,"
                                + " version, created_at, updated_at) VALUES (?, 77001, ?, ?, ?, ?, ?, 'OPEN', ?, 0, UTC_TIMESTAMP(3),"
                                + " UTC_TIMESTAMP(3))")
                .params(
                        id,
                        type,
                        refType,
                        String.valueOf(id + 1),
                        detail,
                        type + ":" + refType + ":" + id,
                        LocalDateTime.now(ZoneOffset.UTC).plusDays(1))
                .update();
        return id;
    }

    long seedReconDiff(String channel, String local) {
        long id = IDS.incrementAndGet();
        jdbc.sql(
                        "INSERT INTO reconcile_diff (id, source, provider, biz_date, diff_type, flow_type, channel_amount, local_amount,"
                                + " currency, status, created_at, updated_at) VALUES (?, 'CHANNEL', 'STRIPE', ?, 'AMOUNT_MISMATCH', 'COLLECT',"
                                + " ?, ?, 'USD', 'OPEN', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .params(id, java.time.LocalDate.now(ZoneOffset.UTC).minusDays(1), usd(channel), usd(local))
                .update();
        return id;
    }

    // ---------------------------------------------------------------- 辅助

    record Seed(String orderNo, String caseNo, String parentNo, long itemId) {}

    Seed seedOrderAndCase(String message) {
        long tag = IDS.incrementAndGet();
        String parentNo = "A1P" + tag;
        String orderNo = "A1O" + tag;
        LocalDateTime paid = LocalDateTime.now(ZoneOffset.UTC).minusDays(1);
        String receiver = "{\"name\":\"" + BUYER_NAME + "\",\"phone\":\"" + BUYER_PHONE + "\",\"email\":\""
                + BUYER_EMAIL
                + "\",\"line1\":\"" + BUYER_STREET + "\",\"line2\":\"\",\"city\":\"Mill Valley\",\"state\":\"CA\","
                + "\"zip\":\"94941\",\"country\":\"US\",\"verified\":true,\"poBox\":false,\"military\":false,"
                + "\"residential\":true,\"normalizedHash\":\"a1hash\"}";
        jdbc.sql("INSERT INTO parent_order (id, parent_order_no, user_id, source, total_item_amount, total_pay_amount,"
                        + " pay_status, pay_no, pay_deadline, paid_at, submit_token, created_at, updated_at)"
                        + " VALUES (?, ?, 956777, 'CART', 40.00, 43.30, 'PAID', ?, ?, ?, ?, ?, ?)")
                .params(IDS.incrementAndGet(), parentNo, "A1PAY" + tag, paid, paid, "a1st" + tag, paid, paid)
                .update();
        jdbc.sql(
                        "INSERT INTO trade_order (id, order_no, parent_order_no, user_id, seller_id, shop_id, fulfillment_type,"
                                + " split_key, warehouse_id, delivery_by, status, flow_code, order_flow_type, flow_version, stage,"
                                + " stage_entered_at, item_amount, freight_amount, pay_amount, pay_no, paid_at, receiver_snapshot,"
                                + " created_at, updated_at) VALUES (?, ?, ?, 956777, 1, 1, 'PHYSICAL', 'g', 1, 'PLATFORM', 'WAIT_SHIP',"
                                + " 'BUILTIN_V1', 'PHYSICAL_PLATFORM', 1, 'WAIT_SHIP', ?, 40.00, 0.00, 43.30, ?, ?, ?, ?, ?)")
                .params(IDS.incrementAndGet(), orderNo, parentNo, paid, "A1PAY" + tag, paid, receiver, paid, paid)
                .update();
        long itemId = IDS.incrementAndGet();
        jdbc.sql("INSERT INTO order_item (item_id, order_no, seller_id, product_id, offer_id, item_type, title,"
                        + " product_snapshot, offer_snapshot, unit_price, regular_price, price_source, price_version, quantity,"
                        + " item_amount, discount_amount, tax_amount, pay_amount, after_sale_policy, created_at, updated_at)"
                        + " VALUES (?, ?, 1, 956001, 956002, 'GOODS', 'Walnut serving tray', '{}', '{}', 20.00, 20.00, 'LIST',"
                        + " 1, 2, 40.00, 0.00, 3.30, 43.30, ?, ?, ?)")
                .params(
                        itemId,
                        orderNo,
                        "{\"returnDays\":30,\"refundOnly\":false,\"freeReturn\":false,\"policyVersion\":\"v1\"}",
                        paid,
                        paid)
                .update();
        for (String[] a : List.of(new String[] {"ITEM_PRICE", "40.00"}, new String[] {"TAX", "3.30"})) {
            jdbc.sql("INSERT INTO order_amount_detail (id, parent_order_no, order_no, item_id, type, amount, bearer,"
                            + " source_id, created_at) VALUES (?, ?, ?, ?, ?, ?, NULL, '', UTC_TIMESTAMP(3))")
                    .params(IDS.incrementAndGet(), parentNo, orderNo, itemId, a[0], usd(a[1]))
                    .update();
        }
        long caseId = IDS.incrementAndGet();
        String caseNo = "A1CS" + caseId;
        jdbc.sql("INSERT INTO cs_case (id, case_no, request_id, `type`, channel, requester_type, requester_id,"
                        + " parent_order_no, order_no, queue_code, status, subject, created_at, updated_at)"
                        + " VALUES (?, ?, ?, 'INQUIRY', 'WEB', 'BUYER', 956777, ?, ?, 'GENERAL', 'NEW', ?,"
                        + " UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .params(caseId, caseNo, "a1-" + caseId, parentNo, orderNo, "Order question - " + BUYER_NAME)
                .update();
        jdbc.sql(
                        "INSERT INTO cs_case_event (id, case_no, event_type, actor_type, actor_id, content, visible_to, created_at)"
                                + " VALUES (?, ?, 'CREATED', 'BUYER', 956777, ?, 'ALL', UTC_TIMESTAMP(3))")
                .params(
                        IDS.incrementAndGet(),
                        caseNo,
                        message + " This is " + BUYER_NAME + ", call " + BUYER_PHONE + " or write " + BUYER_EMAIL
                                + ". Ship to " + BUYER_STREET + ".")
                .update();
        return new Seed(orderNo, caseNo, parentNo, itemId);
    }

    long seedReview(String status, int rating, String content) {
        long id = IDS.incrementAndGet();
        jdbc.sql(
                        "INSERT INTO review (id, seq, item_id, user_id, seller_id, product_id, offer_id, offer_snapshot, rating,"
                                + " content, family_id, author_name, status, created_at, published_at, updated_at)"
                                + " VALUES (?, 0, ?, ?, 1, 956001, 956002, ?, ?, ?, ?, 'R. F.', ?, UTC_TIMESTAMP(3), ?,"
                                + " UTC_TIMESTAMP(3))")
                .params(
                        id,
                        id,
                        id,
                        "{\"title\":\"Walnut serving tray\"}",
                        rating,
                        content,
                        id,
                        status,
                        "PUBLISHED".equals(status) ? LocalDateTime.now(ZoneOffset.UTC) : null)
                .update();
        return id;
    }

    String status(long reviewId) {
        return jdbc.sql("SELECT status FROM review WHERE id = ?")
                .param(reviewId)
                .query(String.class)
                .single();
    }

    ActionSubmitResult submit(String action, String inputJson, boolean tainted) {
        return gateway.submit(new ActionRequest(
                action, BIZ, inputJson, "ROLE:cs", null, null, "ai1-it-" + IDS.incrementAndGet(), tainted));
    }

    InboxItemView pending(String action, String target) {
        List<InboxItemView> items = inbox.pending(action, target);
        assertThat(items).as(action + " " + target).hasSize(1);
        return items.getFirst();
    }

    long events(String caseNo, String type) {
        return jdbc.sql("SELECT COUNT(*) FROM cs_case_event WHERE case_no = ? AND event_type = ?")
                .params(caseNo, type)
                .query(Long.class)
                .single();
    }

    void policy(String action, String level, String limits) {
        jdbc.sql("UPDATE agt_action_policy SET level = ?, limits = ?, version = version + 1"
                        + " WHERE action_code = ? AND biz_code = 'self.vsmall.2c'")
                .params(level, limits, action)
                .update();
    }

    void flag(String key, boolean on) {
        jdbc.sql("UPDATE feature_flag SET enabled = ? WHERE flag_key = ?")
                .params(on ? 1 : 0, key)
                .update();
        flags.invalidate();
    }

    static BigDecimal usd(String v) {
        return new BigDecimal(v);
    }
}
