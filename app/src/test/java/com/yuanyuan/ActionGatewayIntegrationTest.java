package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.agent.api.ActionGatewayApi;
import com.yuanyuan.agent.api.ActionLevel;
import com.yuanyuan.agent.api.ActionRequest;
import com.yuanyuan.agent.api.ActionSubmitResult;
import com.yuanyuan.agent.api.AgentAction;
import com.yuanyuan.agent.api.DryRunResult;
import com.yuanyuan.agent.api.InboxApi;
import com.yuanyuan.agent.api.InboxApi.InboxItemView;
import com.yuanyuan.agent.api.LimitSpec;
import com.yuanyuan.agent.api.RejectReason;
import com.yuanyuan.agent.api.RiskProfile;
import com.yuanyuan.agent.api.RollbackHandle;
import com.yuanyuan.agent.api.ValidationResult;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.events.agent.ActionExecuted;
import com.yuanyuan.events.agent.ActionRolledBack;
import com.yuanyuan.events.agent.InboxItemCreated;
import com.yuanyuan.product.api.AttrValue;
import com.yuanyuan.product.api.AttributeType;
import com.yuanyuan.product.api.CatalogAdminApi;
import com.yuanyuan.product.api.CatalogAdminApi.ProductAdminView;
import com.yuanyuan.product.api.DataSource;
import com.yuanyuan.product.api.InputType;
import com.yuanyuan.product.api.MediaInput;
import com.yuanyuan.product.api.ProductType;
import com.yuanyuan.spi.BizContext;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.context.annotation.Bean;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * AI 动作网关与收件箱（平台 SPI 计划 N2 验收，设计变更 platform-spi #520–#539），示例动作改商品标题经商品模块真实的后台保存接口，MySQL + Redis + HTTP：
 *
 * <ul>
 *   <li>{@code l1GoesToInboxThenApplies}：L1 提交后标题未变、收件箱一条待批准；批准后生效（其余内容不变），重复批准不再执行；人批准的动作也能撤销；
 *   <li>{@code l2WithinLimitAppliesAndRollsBack}：L2 限额内提交即生效并发 ActionExecuted；撤销后标题恢复并发 ActionRolledBack；
 *   <li>{@code overLimitFallsBackToInbox}：同日第 3 次（perDay = 2）与同一商品同周第 2 次（perProductPerWeek = 1）不执行，进收件箱并标超限额；
 *   <li>{@code killSwitchMakesAllSuggestOnly}：总开关打开后 L2 提交只建议，不能批准执行；
 *   <li>{@code childIdentityInheritsParentLevel}：只在 self.vsmall.2c 配 L2，以 dropship.self.vsmall.2c 提交按 L2 执行；
 *   <li>{@code idempotentSubmit}、{@code shadowRecordsWithoutExecuting}；校验不过、外部文本、开关关闭、驳回、修改后批准、撤销冲突、自动执行失败改走收件箱；
 *   <li>{@code httpPermissionsAndAudit}：无 agent:inbox 的账号（仓库）403；运营能处理收件箱、不能改级别；管理员经接口改级别、开关、提交、批准与撤销，均记审计。
 * </ul>
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ActionGatewayIntegrationTest {

    static final String SELF = "self.vsmall.2c";
    static final String DROPSHIP = "dropship.self.vsmall.2c";
    static final String TITLE_ACTION = "product.title.update";
    static final String FAILING_ACTION = "test.always-fails";
    static final String INBOX = "/api/admin/v1/agent/inbox";
    static final String POLICIES = "/api/admin/v1/agent/policies";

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
        AgentEvents agentEvents() {
            return new AgentEvents();
        }

        @Bean
        AgentAction<FailingInput, String> alwaysFails() {
            return new FailingAction();
        }
    }

    public static class AgentEvents {
        final List<Object> received = new CopyOnWriteArrayList<>();

        @EventListener
        public void on(ActionExecuted e) {
            received.add(e);
        }

        @EventListener
        public void on(ActionRolledBack e) {
            received.add(e);
        }

        @EventListener
        public void on(InboxItemCreated e) {
            received.add(e);
        }

        <T> List<T> of(Class<T> type) {
            return received.stream().filter(type::isInstance).map(type::cast).toList();
        }
    }

    public record FailingInput(String note) {}

    /** 自动执行时总是抛错的测试动作（验证执行失败整体回滚并改走收件箱）。 */
    static class FailingAction implements AgentAction<FailingInput, String> {
        @Override
        public String code() {
            return FAILING_ACTION;
        }

        @Override
        public String name() {
            return "test";
        }

        @Override
        public Class<FailingInput> inputType() {
            return FailingInput.class;
        }

        @Override
        public LimitSpec limits() {
            return LimitSpec.none();
        }

        @Override
        public RiskProfile risk() {
            return new RiskProfile(true, false, false, false);
        }

        @Override
        public ValidationResult validate(FailingInput input, BizContext biz) {
            return ValidationResult.ok();
        }

        @Override
        public DryRunResult dryRun(FailingInput input) {
            return new DryRunResult("test:1", "boom", Map.of(), null, null);
        }

        @Override
        public String execute(FailingInput input, String idempotencyKey, long operatorId) {
            throw new IllegalStateException("downstream unavailable");
        }

        @Override
        public Optional<RollbackHandle> rollbackHandle(String output) {
            return Optional.empty();
        }

        @Override
        public void rollback(RollbackHandle handle, String idempotencyKey, long operatorId) {}
    }

    @LocalServerPort
    int port;

    @Autowired
    ActionGatewayApi gateway;

    @Autowired
    InboxApi inbox;

    @Autowired
    CatalogAdminApi catalog;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    DbFeatureFlags flags;

    @Autowired
    AgentEvents events;

    @Autowired
    JsonMapper json;

    final List<Long> products = new ArrayList<>();
    long attributeId;
    Browser admin;
    Browser ops;
    Browser cs;
    Browser warehouse;

    @BeforeAll
    void seedCatalogAndLogin() throws Exception {
        long category = catalog.saveCategory(new CatalogAdminApi.SaveCategoryCommand(
                null, 0, "N2 Cables", 0, null, null, null, List.of(), null, null));
        attributeId = catalog.saveAttribute(new CatalogAdminApi.SaveAttributeCommand(
                null, "n2_material", "Material", AttributeType.NORMAL, InputType.TEXT, null, List.of()));
        catalog.saveCategoryTemplate(
                category, List.of(new CatalogAdminApi.CategoryAttrItem(attributeId, false, false, 0)));
        for (int i = 1; i <= 8; i++) {
            // 没有规格属性的产品一款只能有一个：每个产品各建一款
            long family = catalog.saveFamily(new CatalogAdminApi.SaveFamilyCommand(
                    null, null, category, null, "N2 Cable Family " + i, null, List.of(), List.of(), 1));
            products.add(catalog.saveProduct(new CatalogAdminApi.SaveProductCommand(
                            null,
                            null,
                            null,
                            family,
                            ProductType.GOODS,
                            null,
                            null,
                            "N2-" + i,
                            "USB-C cable " + i,
                            List.of(),
                            List.of(new AttrValue(attributeId, null, "Braided nylon", null)),
                            "https://static.example.test/n2/" + i + ".jpg",
                            List.of(new MediaInput("IMAGE", "https://static.example.test/n2/" + i + "-a.jpg", "front")),
                            "<p>Fast charging cable</p>",
                            null,
                            null,
                            null,
                            null,
                            null,
                            DataSource.PLATFORM,
                            List.of("Fast", "Durable", "Long"),
                            List.of("1 x cable"),
                            null,
                            1))
                    .productId());
        }
        admin = new Browser();
        enroll(admin, "admin@example.test", "Test-Admin-Password-1");
        ops = signIn(created("2", "selfops"));
        cs = signIn(created("4", "cs"));
        warehouse = signIn(created("3", "warehouse"));
    }

    @BeforeEach
    void reset() {
        jdbc.sql("DELETE FROM agt_inbox_item").update();
        jdbc.sql("DELETE FROM agt_action_run").update();
        jdbc.sql("DELETE FROM agt_action_counter").update();
        jdbc.sql("DELETE FROM agt_action_policy").update();
        flag("agent.gateway", true);
        flag("agent.suggest-only", false);
        events.received.clear();
    }

    // ---------------------------------------------------------------- 辅助

    void flag(String key, boolean on) {
        jdbc.sql("UPDATE feature_flag SET enabled = ? WHERE flag_key = ?")
                .params(on ? 1 : 0, key)
                .update();
        flags.invalidate();
    }

    void policy(String biz, String level, String limits, boolean shadow) {
        jdbc.sql("""
                        INSERT INTO agt_action_policy (id, action_code, biz_code, level, limits, shadow, changed_by, changed_at, version, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3))""")
                .params(System.nanoTime(), TITLE_ACTION, biz, level, limits, shadow ? 1 : 0)
                .update();
    }

    ActionSubmitResult submit(long productId, String title, String biz) {
        return submit(productId, title, biz, UUID.randomUUID().toString(), false);
    }

    ActionSubmitResult submit(long productId, String title, String biz, String key, boolean tainted) {
        return gateway.submit(new ActionRequest(
                TITLE_ACTION,
                BizContext.of(biz),
                "{\"productId\":" + productId + ",\"newTitle\":\"" + title + "\",\"reason\":\"clearer\"}",
                "ROLE:product-editor",
                "Search terms show buyers look for braided cables",
                null,
                key,
                tainted));
    }

    String title(long productId) {
        return jdbc.sql("SELECT title FROM product WHERE id = ?")
                .param(productId)
                .query(String.class)
                .single();
    }

    long runs() {
        return jdbc.sql("SELECT COUNT(*) FROM agt_action_run").query(Long.class).single();
    }

    Map<String, Object> run(long runId) {
        return jdbc.sql("SELECT * FROM agt_action_run WHERE id = ?")
                .param(runId)
                .query()
                .singleRow();
    }

    static BizException bizError(Runnable r) {
        BizException e = catchThrowableOfType(BizException.class, r::run);
        assertThat(e).as("expected BizException").isNotNull();
        return e;
    }

    // ---------------------------------------------------------------- 验收

    @Test
    @Order(1)
    void l1GoesToInboxThenApplies() {
        policy(SELF, "L1", "{}", false);
        long p = products.get(0);
        ProductAdminView before = catalog.getProduct(p);

        ActionSubmitResult r = submit(p, "USB-C braided cable 1", SELF);
        assertThat(r.status()).isEqualTo("PENDING");
        assertThat(r.level()).isEqualTo(ActionLevel.L1);
        assertThat(r.levelSource()).isEqualTo(SELF);
        assertThat(title(p)).isEqualTo("USB-C cable 1");
        InboxItemView item = inbox.get(r.inboxItemId());
        assertThat(item.type()).isEqualTo("PREPARED");
        assertThat(item.status()).isEqualTo("PENDING");
        assertThat(item.impact()).isEqualTo("\"USB-C cable 1\" → \"USB-C braided cable 1\"");
        assertThat(item.summary()).isEqualTo("Search terms show buyers look for braided cables");
        assertThat(events.of(InboxItemCreated.class)).hasSize(1);

        InboxItemView approved = inbox.approve(item.id(), 7L);
        assertThat(approved.status()).isEqualTo("APPROVED");
        assertThat(approved.runStatus()).isEqualTo("EXECUTED");
        assertThat(approved.approvedWithoutEdit()).isTrue();
        assertThat(approved.rollbackable()).isTrue();
        assertThat(title(p)).isEqualTo("USB-C braided cable 1");
        assertThat(run(r.runId())).containsEntry("status", "EXECUTED").containsEntry("executed_by", 7L);
        // 只换了标题（slug 随标题生成，与运营在编辑页改标题相同）：属性、媒体、详情、卖点、来源等原样保留
        ProductAdminView after = catalog.getProduct(p);
        assertThat(after.version()).isEqualTo(before.version() + 1);
        assertThat(after)
                .usingRecursiveComparison()
                .ignoringFields("title", "version", "slug")
                .isEqualTo(before);
        assertThat(events.of(ActionExecuted.class)).singleElement().satisfies(e -> {
            assertThat(e.auto()).isFalse();
            assertThat(e.operatorId()).isEqualTo(7L);
            assertThat(e.target()).isEqualTo("product:" + p);
            assertThat(e.bizCode()).isEqualTo(SELF);
        });

        // 重复批准不再执行
        assertThat(bizError(() -> inbox.approve(item.id(), 7L)).code()).isEqualTo("AGT_INBOX_ALREADY_DECIDED");
        assertThat(catalog.getProduct(p).version()).isEqualTo(before.version() + 1);

        // 人批准后生效的动作同样可以一键撤销
        InboxItemView undone = inbox.rollback(r.runId(), 7L);
        assertThat(undone.runStatus()).isEqualTo("ROLLED_BACK");
        assertThat(undone.rollbackable()).isFalse();
        assertThat(title(p)).isEqualTo("USB-C cable 1");
    }

    @Test
    @Order(2)
    void l2WithinLimitAppliesAndRollsBack() {
        policy(SELF, "L2", "{\"perDay\": 2}", false);
        long p = products.get(1);

        ActionSubmitResult r = submit(p, "USB-C braided cable 2", SELF);
        assertThat(r.status()).isEqualTo("EXECUTED");
        assertThat(r.level()).isEqualTo(ActionLevel.L2);
        assertThat(title(p)).isEqualTo("USB-C braided cable 2");
        assertThat(events.of(ActionExecuted.class)).singleElement().satisfies(e -> {
            assertThat(e.auto()).isTrue();
            assertThat(e.operatorId()).isZero();
            assertThat(e.level()).isEqualTo("L2");
        });
        InboxItemView notice = inbox.get(r.inboxItemId());
        assertThat(notice.type()).isEqualTo("EXECUTED");
        assertThat(notice.status()).isEqualTo("NOTICE");
        assertThat(notice.rollbackable()).isTrue();
        // 已自动执行的通知不能再批准或驳回
        assertThat(bizError(() -> inbox.approve(notice.id(), 7L)).code()).isEqualTo("AGT_INBOX_ALREADY_DECIDED");
        assertThat(bizError(() -> inbox.reject(notice.id(), RejectReason.WRONG, null, 7L))
                        .code())
                .isEqualTo("AGT_INBOX_ALREADY_DECIDED");

        InboxItemView undone = inbox.rollback(r.runId(), 9L);
        assertThat(undone.runStatus()).isEqualTo("ROLLED_BACK");
        assertThat(title(p)).isEqualTo("USB-C cable 2");
        assertThat(events.of(ActionRolledBack.class)).singleElement().satisfies(e -> {
            assertThat(e.bizNo()).isEqualTo(String.valueOf(r.runId()));
            assertThat(e.operatorId()).isEqualTo(9L);
        });
        assertThat(run(r.runId())).containsEntry("rolled_back_by", 9L);
        assertThat(bizError(() -> inbox.rollback(r.runId(), 9L)).code()).isEqualTo("AGT_ROLLBACK_NOT_AVAILABLE");
    }

    @Test
    @Order(3)
    void overLimitFallsBackToInbox() {
        policy(SELF, "L2", "{\"perDay\": 2, \"perProductPerWeek\": 1}", false);
        assertThat(submit(products.get(2), "Cable A", SELF).status()).isEqualTo("EXECUTED");
        assertThat(submit(products.get(3), "Cable B", SELF).status()).isEqualTo("EXECUTED");

        ActionSubmitResult third = submit(products.get(4), "Cable C", SELF);
        assertThat(third.status()).isEqualTo("PENDING");
        assertThat(third.level()).isEqualTo(ActionLevel.L1);
        assertThat(third.policyLevel()).isEqualTo(ActionLevel.L2);
        assertThat(third.flags()).containsExactly("OVER_LIMIT");
        assertThat(title(products.get(4))).isEqualTo("USB-C cable 5");
        InboxItemView item = inbox.get(third.inboxItemId());
        assertThat(item.type()).isEqualTo("PREPARED");
        assertThat(item.flags()).contains("OVER_LIMIT");

        // 同一商品同一业务周第 2 次：每日次数没满也超（按商品计数）；超限的提交不占用计数
        jdbc.sql("DELETE FROM agt_action_counter WHERE window_kind = 'DAY'").update();
        ActionSubmitResult again = submit(products.get(2), "Cable A2", SELF);
        assertThat(again.status()).isEqualTo("PENDING");
        assertThat(again.flags()).containsExactly("OVER_LIMIT");
        assertThat(title(products.get(2))).isEqualTo("Cable A");
        assertThat(jdbc.sql("SELECT used_count FROM agt_action_counter WHERE window_kind = 'DAY'")
                        .query(Integer.class)
                        .single())
                .isZero();
    }

    @Test
    @Order(4)
    void killSwitchMakesAllSuggestOnly() {
        policy(SELF, "L2", "{}", false);
        flag("agent.suggest-only", true);
        long p = products.get(5);

        ActionSubmitResult r = submit(p, "Suggested title", SELF);
        assertThat(r.status()).isEqualTo("SUGGESTED");
        assertThat(r.level()).isEqualTo(ActionLevel.L0);
        assertThat(r.flags()).containsExactly("KILL_SWITCH");
        assertThat(title(p)).isEqualTo("USB-C cable 6");
        InboxItemView item = inbox.get(r.inboxItemId());
        assertThat(item.type()).isEqualTo("SUGGESTION");
        assertThat(bizError(() -> inbox.approve(item.id(), 7L)).code()).isEqualTo("AGT_INBOX_NOT_EXECUTABLE");
        assertThat(title(p)).isEqualTo("USB-C cable 6");
        // 只建议的条目可以忽略
        assertThat(inbox.reject(item.id(), RejectReason.NOT_NOW, null, 7L).status())
                .isEqualTo("REJECTED");
        assertThat(run(r.runId())).containsEntry("status", "DISCARDED");
    }

    @Test
    @Order(5)
    void childIdentityInheritsParentLevel() {
        policy(SELF, "L2", "{}", false);
        long p = products.get(6);
        ActionSubmitResult r = submit(p, "Dropship cable", DROPSHIP);
        assertThat(r.status()).isEqualTo("EXECUTED");
        assertThat(r.level()).isEqualTo(ActionLevel.L2);
        assertThat(r.levelSource()).isEqualTo(SELF);
        assertThat(title(p)).isEqualTo("Dropship cable");
        assertThat(run(r.runId())).containsEntry("biz_code", DROPSHIP).containsEntry("level_source", SELF);

        // 子身份自己配了策略就整条用自己的（不合并父身份的级别）
        policy(DROPSHIP, "L1", "{}", false);
        ActionSubmitResult own = submit(p, "Dropship cable v2", DROPSHIP);
        assertThat(own.status()).isEqualTo("PENDING");
        assertThat(own.levelSource()).isEqualTo(DROPSHIP);
        // 整条链都没配置时为 L0（只建议）
        jdbc.sql("DELETE FROM agt_action_policy").update();
        ActionSubmitResult none = submit(p, "Dropship cable v3", DROPSHIP);
        assertThat(none.status()).isEqualTo("SUGGESTED");
        assertThat(none.levelSource()).isEmpty();
    }

    @Test
    @Order(6)
    void idempotentSubmit() {
        policy(SELF, "L1", "{}", false);
        String key = "n2-idem-" + UUID.randomUUID();
        ActionSubmitResult first = submit(products.get(7), "Idempotent", SELF, key, false);
        ActionSubmitResult second = submit(products.get(7), "Idempotent", SELF, key, false);
        assertThat(second.runId()).isEqualTo(first.runId());
        assertThat(second.inboxItemId()).isEqualTo(first.inboxItemId());
        assertThat(second.duplicate()).isTrue();
        assertThat(first.duplicate()).isFalse();
        assertThat(runs()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM agt_inbox_item")
                        .query(Long.class)
                        .single())
                .isEqualTo(1);
    }

    @Test
    @Order(7)
    void shadowRecordsWithoutExecuting() {
        policy(SELF, "L2", "{\"perDay\": 5}", true);
        long p = products.get(7);
        String original = title(p);
        ActionSubmitResult r = submit(p, "Shadow title", SELF);
        assertThat(r.status()).isEqualTo("SHADOWED");
        assertThat(r.flags()).containsExactly("SHADOW");
        assertThat(title(p)).isEqualTo(original);
        assertThat(events.of(ActionExecuted.class)).isEmpty();
        InboxItemView item = inbox.get(r.inboxItemId());
        assertThat(item.type()).isEqualTo("PREPARED");
        assertThat(item.flags()).contains("SHADOW");

        InboxItemView approved = inbox.approve(item.id(), 7L);
        assertThat(approved.shadowDecision()).isEqualTo("AGREE");
        assertThat(title(p)).isEqualTo("Shadow title");

        // 驳回影子记录 = 与自动执行不一致
        ActionSubmitResult r2 = submit(products.get(6), "Shadow rejected", SELF);
        InboxItemView rejected = inbox.reject(r2.inboxItemId(), RejectReason.WRONG, "too long", 7L);
        assertThat(rejected.shadowDecision()).isEqualTo("DISAGREE");
        assertThat(rejected.rejectReason()).isEqualTo("WRONG");
        assertThat(rejected.runStatus()).isEqualTo("DISCARDED");
    }

    @Test
    @Order(8)
    void validationTaintAndSwitches() {
        policy(SELF, "L2", "{}", false);
        // 校验不过：记 REJECTED，不进收件箱
        ActionSubmitResult blank = submit(products.get(0), " ", SELF);
        assertThat(blank.status()).isEqualTo("REJECTED");
        assertThat(blank.inboxItemId()).isNull();
        assertThat(blank.errors()).containsExactly("title.blank");
        ActionSubmitResult missing = submit(999_999_999L, "Nope", SELF);
        assertThat(missing.errors()).containsExactly("product.notFound");
        ActionSubmitResult malformed = gateway.submit(new ActionRequest(
                TITLE_ACTION,
                BizContext.of(SELF),
                "not json",
                "ROLE:x",
                null,
                null,
                "malformed-" + UUID.randomUUID(),
                false));
        assertThat(malformed.errors()).containsExactly("input.malformed");
        assertThat(submit(products.get(0), "x".repeat(151), SELF).errors()).containsExactly("title.tooLong");
        assertThat(submit(products.get(0), title(products.get(0)), SELF).errors())
                .containsExactly("title.unchanged");

        // 读过外部文本：不得高于 L1
        ActionSubmitResult tainted = submit(
                products.get(0), "From buyer message", SELF, UUID.randomUUID().toString(), true);
        assertThat(tainted.status()).isEqualTo("PENDING");
        assertThat(tainted.flags()).containsExactly("TAINTED");

        // 未登记的动作、网关开关关闭
        assertThat(bizError(() -> gateway.submit(new ActionRequest(
                                "nope.action",
                                BizContext.of(SELF),
                                "{}",
                                "ROLE:x",
                                null,
                                null,
                                "k-" + UUID.randomUUID(),
                                false)))
                        .code())
                .isEqualTo("AGT_ACTION_NOT_FOUND");
        flag("agent.gateway", false);
        assertThat(bizError(() -> submit(products.get(0), "Off", SELF)).code()).isEqualTo("AGT_GATEWAY_DISABLED");
    }

    @Test
    @Order(9)
    void approveWithEditRejectAndRollbackConflict() {
        policy(SELF, "L1", "{}", false);
        long p = products.get(3);
        ActionSubmitResult r = submit(p, "AI wording", SELF);
        InboxItemView edited =
                inbox.approveWithEdit(r.inboxItemId(), "{\"productId\":" + p + ",\"newTitle\":\"Human wording\"}", 7L);
        assertThat(edited.approvedWithoutEdit()).isFalse();
        assertThat(edited.executedInputJson()).contains("Human wording");
        assertThat(title(p)).isEqualTo("Human wording");
        // 修改后不合法：不执行，条目仍待处理
        ActionSubmitResult r2 = submit(p, "Another", SELF);
        assertThat(bizError(() -> inbox.approveWithEdit(
                                r2.inboxItemId(), "{\"productId\":" + p + ",\"newTitle\":\"\"}", 7L))
                        .code())
                .isEqualTo("AGT_ACTION_INVALID_INPUT");
        assertThat(inbox.get(r2.inboxItemId()).status()).isEqualTo("PENDING");

        // 生效后标题又被人改过：撤销拒绝，不覆盖
        ProductAdminView v = catalog.getProduct(p);
        jdbc.sql("UPDATE product SET title = 'Edited by someone else', version = version + 1 WHERE id = ?")
                .param(p)
                .update();
        assertThat(bizError(() -> inbox.rollback(r.runId(), 7L)).code()).isEqualTo("AGT_ROLLBACK_CONFLICT");
        assertThat(title(p)).isEqualTo("Edited by someone else");
        assertThat(run(r.runId())).containsEntry("status", "EXECUTED");
        assertThat(v.version()).isPositive();

        // 批量批准：逐条执行，失败的带错误码
        ActionSubmitResult a = submit(products.get(4), "Batch A", SELF);
        List<InboxApi.BatchItemResult> batch = inbox.batchApprove(List.of(a.inboxItemId(), 424242L), 7L);
        assertThat(batch).extracting(InboxApi.BatchItemResult::ok).containsExactly(true, false);
        assertThat(batch.get(1).errorCode()).isEqualTo("AGT_INBOX_ITEM_NOT_FOUND");
        assertThat(title(products.get(4))).isEqualTo("Batch A");
        assertThat(inbox.list(new InboxApi.InboxFilter("PENDING", "PREPARED", TITLE_ACTION), new PageQuery(1, 20))
                        .items())
                .extracting(InboxItemView::id)
                .containsExactly(r2.inboxItemId());
    }

    @Test
    @Order(10)
    void autoExecutionFailureRollsBackAndGoesToInbox() {
        jdbc.sql("""
                        INSERT INTO agt_action_policy (id, action_code, biz_code, level, limits, shadow, changed_by, changed_at, version, created_at)
                        VALUES (77, ?, '2c', 'L3', '{}', 0, 0, UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3))""").param(FAILING_ACTION).update();
        ActionSubmitResult r = gateway.submit(new ActionRequest(
                FAILING_ACTION,
                BizContext.of(SELF),
                "{\"note\":\"x\"}",
                "ROLE:ops",
                null,
                null,
                "fail-" + UUID.randomUUID(),
                false));
        assertThat(r.status()).isEqualTo("PENDING");
        assertThat(r.level()).isEqualTo(ActionLevel.L1);
        assertThat(r.levelSource()).isEqualTo("2c");
        assertThat(r.flags()).containsExactly("EXECUTION_FAILED");
        assertThat(runs()).isEqualTo(1);
        assertThat(inbox.get(r.inboxItemId()).flags()).contains("EXECUTION_FAILED");
        assertThat(events.of(ActionExecuted.class)).isEmpty();
    }

    @Test
    @Order(11)
    void httpPermissionsAndAudit() throws Exception {
        // 预置策略（迁移写入）：改商品标题在自营身份上 L1；@BeforeEach 清掉了，这里通过接口重新配
        // 变更 5-#795：客服（id 4）有 agent:inbox（只限客服类，见 inboxScopeForCustomerService），无 agent:inbox 的改用仓库（id 3）
        assertThat(warehouse.get(INBOX).statusCode()).isEqualTo(403);
        assertThat(warehouse.send("POST", INBOX + "/1/approve", "{}").statusCode())
                .isEqualTo(403);
        assertThat(ops.get(INBOX).statusCode()).isEqualTo(200);
        assertThat(ops.get(POLICIES + "?actionCode=" + TITLE_ACTION).statusCode())
                .isEqualTo(403);
        assertThat(ops.send("PUT", POLICIES, "{}").statusCode()).isEqualTo(403);

        JsonNode actions = body(admin.get(POLICIES + "/actions"));
        List<String> codes = new ArrayList<>();
        actions.forEach(a -> codes.add(a.get("code").asString()));
        assertThat(codes).contains(TITLE_ACTION);

        body(admin.send(
                "PUT",
                POLICIES,
                "{\"actionCode\":\"" + TITLE_ACTION + "\",\"bizCode\":\"" + SELF
                        + "\",\"level\":\"L1\",\"limits\":{\"perDay\":3},\"shadow\":false,\"reason\":\"start\"}"));
        assertError(
                admin.send(
                        "PUT",
                        POLICIES,
                        "{\"actionCode\":\"" + TITLE_ACTION + "\",\"bizCode\":\"" + SELF
                                + "\",\"level\":\"L2\",\"limits\":{\"perHour\":3},\"shadow\":false,\"version\":0}"),
                400,
                "AGT_POLICY_INVALID");
        JsonNode tree = body(admin.get(POLICIES + "?actionCode=" + TITLE_ACTION));
        JsonNode dropship = node(tree, DROPSHIP);
        assertThat(dropship.get("effectiveLevel").asString()).isEqualTo("L1");
        assertThat(dropship.get("source").asString()).isEqualTo(SELF);
        assertThat(dropship.get("own").isNull()).isTrue();
        assertThat(node(tree, "2c").get("effectiveLevel").asString()).isEqualTo("L0");

        // 管理员手动提交（走同一个网关）→ 运营在收件箱批准 → 生效 → 撤销
        long p = products.get(5);
        JsonNode submitted = body(admin.send(
                "POST",
                POLICIES + "/submit",
                json.writeValueAsString(Map.of(
                        "actionCode",
                        TITLE_ACTION,
                        "bizCode",
                        SELF,
                        "inputJson",
                        "{\"productId\":" + p + ",\"newTitle\":\"Walkthrough title\"}",
                        "evidence",
                        "manual check"))));
        assertThat(submitted.get("status").asString()).isEqualTo("PENDING");
        long itemId = submitted.get("inboxItemId").asLong();
        long runId = submitted.get("runId").asLong();
        JsonNode page = body(ops.get(INBOX + "?status=PENDING"));
        assertThat(page.get("total").asLong()).isEqualTo(1);
        assertThat(page.get("items").get(0).get("source").asString()).startsWith("USER:");
        JsonNode approved = body(ops.send("POST", INBOX + "/" + itemId + "/approve", "{}"));
        assertThat(approved.get("runStatus").asString()).isEqualTo("EXECUTED");
        assertThat(title(p)).isEqualTo("Walkthrough title");
        assertError(ops.send("POST", INBOX + "/" + itemId + "/approve", "{}"), 409, "AGT_INBOX_ALREADY_DECIDED");
        JsonNode undone = body(ops.send("POST", INBOX + "/runs/" + runId + "/rollback", "{}"));
        assertThat(undone.get("runStatus").asString()).isEqualTo("ROLLED_BACK");
        assertThat(title(p)).isEqualTo("USB-C cable 6");

        // 驳回、批量批准
        JsonNode s2 = body(admin.send(
                "POST",
                POLICIES + "/submit",
                json.writeValueAsString(Map.of(
                        "actionCode",
                        TITLE_ACTION,
                        "bizCode",
                        SELF,
                        "inputJson",
                        "{\"productId\":" + p + ",\"newTitle\":\"Rejected\"}"))));
        JsonNode rejected = body(ops.send(
                "POST",
                INBOX + "/" + s2.get("inboxItemId").asLong() + "/reject",
                "{\"reason\":\"POLICY\",\"note\":\"no\"}"));
        assertThat(rejected.get("status").asString()).isEqualTo("REJECTED");
        JsonNode s3 = body(admin.send(
                "POST",
                POLICIES + "/submit",
                json.writeValueAsString(Map.of(
                        "actionCode",
                        TITLE_ACTION,
                        "bizCode",
                        SELF,
                        "inputJson",
                        "{\"productId\":" + p + ",\"newTitle\":\"Batch\"}"))));
        JsonNode batch = body(ops.send(
                "POST",
                INBOX + "/batch-approve",
                "{\"itemIds\":[" + s3.get("inboxItemId").asLong() + ",1]}"));
        assertThat(batch.get(0).get("ok").asBoolean()).isTrue();
        assertThat(batch.get(1).get("errorCode").asString()).isEqualTo("AGT_INBOX_ITEM_NOT_FOUND");
        JsonNode s4 = body(admin.send(
                "POST",
                POLICIES + "/submit",
                json.writeValueAsString(Map.of(
                        "actionCode",
                        TITLE_ACTION,
                        "bizCode",
                        SELF,
                        "inputJson",
                        "{\"productId\":" + p + ",\"newTitle\":\"Batch two\"}"))));
        JsonNode edited = body(ops.send(
                "POST",
                INBOX + "/" + s4.get("inboxItemId").asLong() + "/approve-with-edit",
                json.writeValueAsString(
                        Map.of("inputJson", "{\"productId\":" + p + ",\"newTitle\":\"Batch edited\"}"))));
        assertThat(edited.get("approvedWithoutEdit").asBoolean()).isFalse();
        assertThat(body(ops.get(INBOX + "/" + s4.get("inboxItemId").asLong()))
                        .get("status")
                        .asString())
                .isEqualTo("APPROVED");

        // 总开关：须二次确认；打开后提交只建议
        JsonNode sw = body(admin.get(POLICIES + "/switches"));
        assertThat(sw.get("gatewayOn").asBoolean()).isTrue();
        assertThat(sw.get("suggestOnly").asBoolean()).isFalse();
        assertError(
                admin.send(
                        "POST",
                        POLICIES + "/suggest-only",
                        "{\"enabled\":true,\"version\":"
                                + sw.get("suggestOnlyVersion").asInt() + "}"),
                400,
                "COMMON_INVALID_ARGUMENT");
        JsonNode on = body(admin.send(
                "POST",
                POLICIES + "/suggest-only",
                "{\"enabled\":true,\"confirm\":true,\"version\":"
                        + sw.get("suggestOnlyVersion").asInt() + "}"));
        assertThat(on.get("suggestOnly").asBoolean()).isTrue();
        flags.invalidate();
        JsonNode suggested = body(admin.send(
                "POST",
                POLICIES + "/submit",
                json.writeValueAsString(Map.of(
                        "actionCode",
                        TITLE_ACTION,
                        "bizCode",
                        SELF,
                        "inputJson",
                        "{\"productId\":" + p + ",\"newTitle\":\"Suggest\"}"))));
        assertThat(suggested.get("status").asString()).isEqualTo("SUGGESTED");
        body(admin.send(
                "POST",
                POLICIES + "/suggest-only",
                "{\"enabled\":false,\"confirm\":true,\"version\":"
                        + on.get("suggestOnlyVersion").asInt() + "}"));

        // 删除本身份的策略后改为继承（整条链没有 → L0）
        int version = node(body(admin.get(POLICIES + "?actionCode=" + TITLE_ACTION)), SELF)
                .get("own")
                .get("version")
                .asInt();
        body(admin.send(
                "POST",
                POLICIES + "/remove",
                "{\"actionCode\":\"" + TITLE_ACTION + "\",\"bizCode\":\"" + SELF + "\",\"version\":" + version + "}"));
        assertThat(node(body(admin.get(POLICIES + "?actionCode=" + TITLE_ACTION)), SELF)
                        .get("effectiveLevel")
                        .asString())
                .isEqualTo("L0");

        assertThat(audits("agent:policy:set")).isEqualTo(1);
        assertThat(audits("agent:policy:remove")).isEqualTo(1);
        assertThat(audits("agent:action:submit")).isEqualTo(5);
        assertThat(audits("agent:inbox:approve")).isEqualTo(2);
        assertThat(audits("agent:inbox:approve-edit")).isEqualTo(1);
        assertThat(audits("agent:inbox:reject")).isEqualTo(1);
        assertThat(audits("agent:run:rollback")).isEqualTo(1);
        assertThat(audits("agent:suggest-only:on")).isEqualTo(1);
        assertThat(audits("agent:suggest-only:off")).isEqualTo(1);
    }

    /**
     * 变更 5-#795：客服只有 agent:inbox（没有 agent:inbox-all），列表、计数、动作下拉只见客服类（cs.*、review.reply）；
     * 对商品类条目查看、批准、驳回、批量批准、撤销一律 403；巡检规则 403。自营运营看全部。
     */
    @Test
    @Order(13)
    void inboxScopeForCustomerService() throws Exception {
        policy(SELF, "L1", "{}", false);
        long p = products.get(6);
        String before = title(p);
        ActionSubmitResult title = submit(p, "Scoped title", SELF);
        assertThat(title.status()).isEqualTo("PENDING");
        long csItem = seedSuggestion("cs.reply.general", "case:CS-SCOPE-1");

        JsonNode csPage = body(cs.get(INBOX));
        assertThat(csPage.get("total").asLong()).isEqualTo(1);
        assertThat(csPage.get("items").get(0).get("actionCode").asString()).isEqualTo("cs.reply.general");
        assertThat(body(cs.get(INBOX + "?actionCode=" + TITLE_ACTION))
                        .get("total")
                        .asLong())
                .isZero();
        assertThat(body(ops.get(INBOX)).get("total").asLong()).isEqualTo(2);
        List<String> csActions = new ArrayList<>();
        body(cs.get(INBOX + "/actions"))
                .forEach(a -> csActions.add(a.get("code").asString()));
        assertThat(csActions)
                .isNotEmpty()
                .contains("cs.reply.general", "review.reply")
                .allSatisfy(c -> assertThat(c.startsWith("cs.") || c.equals("review.reply"))
                        .as(c)
                        .isTrue());
        List<String> opsActions = new ArrayList<>();
        body(ops.get(INBOX + "/actions"))
                .forEach(a -> opsActions.add(a.get("code").asString()));
        assertThat(opsActions).contains(TITLE_ACTION, "cs.reply.general");

        long titleItem = title.inboxItemId();
        assertError(cs.get(INBOX + "/" + titleItem), 403, "COMMON_FORBIDDEN");
        assertError(cs.send("POST", INBOX + "/" + titleItem + "/approve", "{}"), 403, "COMMON_FORBIDDEN");
        assertError(
                cs.send("POST", INBOX + "/" + titleItem + "/approve-with-edit", "{\"inputJson\":\"{}\"}"),
                403,
                "COMMON_FORBIDDEN");
        assertError(
                cs.send("POST", INBOX + "/" + titleItem + "/reject", "{\"reason\":\"WRONG\"}"),
                403,
                "COMMON_FORBIDDEN");
        JsonNode batch = body(cs.send("POST", INBOX + "/batch-approve", "{\"itemIds\":[" + titleItem + "]}"));
        assertThat(batch.get(0).get("ok").asBoolean()).isFalse();
        assertThat(batch.get(0).get("errorCode").asString()).isEqualTo("COMMON_FORBIDDEN");
        assertThat(cs.get("/api/admin/v1/agent/patrol/rules").statusCode()).isEqualTo(403);
        assertThat(ops.get("/api/admin/v1/agent/patrol/rules").statusCode()).isEqualTo(200);
        assertThat(title(p)).isEqualTo(before);

        // 客服类条目：客服能看、能忽略（驳回）
        assertThat(body(cs.get(INBOX + "/" + csItem)).get("actionCode").asString())
                .isEqualTo("cs.reply.general");
        assertThat(body(cs.send("POST", INBOX + "/" + csItem + "/reject", "{\"reason\":\"NOT_NOW\"}"))
                        .get("status")
                        .asString())
                .isEqualTo("REJECTED");

        // 运营批准商品类条目后，客服不能撤销
        body(ops.send("POST", INBOX + "/" + titleItem + "/approve", "{}"));
        assertError(cs.send("POST", INBOX + "/runs/" + title.runId() + "/rollback", "{}"), 403, "COMMON_FORBIDDEN");
        assertThat(body(ops.send("POST", INBOX + "/runs/" + title.runId() + "/rollback", "{}"))
                        .get("runStatus")
                        .asString())
                .isEqualTo("ROLLED_BACK");
    }

    /** 直接写一条只建议的条目（客服类动作的提交依赖真实工单，这里只验范围）。 */
    long seedSuggestion(String actionCode, String target) {
        long runId = System.nanoTime();
        long itemId = runId + 1;
        jdbc.sql("INSERT INTO agt_action_run (id, action_code, biz_code, idempotency_key, source, input_json, level,"
                        + " policy_level, target, status, created_at, updated_at) VALUES (?, ?, ?, ?, 'ROLE:cs', JSON_OBJECT(),"
                        + " 'L0', 'L0', ?, 'SUGGESTED', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .params(runId, actionCode, SELF, "scope-" + runId, target)
                .update();
        jdbc.sql("INSERT INTO agt_inbox_item (id, run_id, action_code, biz_code, type, status, level, target, summary,"
                        + " created_at, updated_at) VALUES (?, ?, ?, ?, 'SUGGESTION', 'PENDING', 'L0', ?, 'scope test',"
                        + " UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .params(itemId, runId, actionCode, SELF, target)
                .update();
        return itemId;
    }

    @Test
    @Order(12)
    void presetPolicyAndRoleGrantsComeFromMigrations() {
        // 迁移：自营运营（id 2）有 agent:inbox；agent:policy 不授给预置角色
        assertThat(jdbc.sql("SELECT JSON_CONTAINS(permissions, '\"agent:inbox\"') FROM admin_role WHERE id = 2")
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM admin_role WHERE JSON_CONTAINS(permissions, '\"agent:policy\"')")
                        .query(Long.class)
                        .single())
                .isZero();
        assertThat(jdbc.sql("SELECT limit_keys FROM agt_action_def WHERE action_code = ?")
                        .param(TITLE_ACTION)
                        .query(String.class)
                        .single())
                .contains("perProductPerWeek");
    }

    // ---------------------------------------------------------------- HTTP 辅助

    static JsonNode node(JsonNode tree, String code) {
        for (JsonNode n : tree) {
            if (n.get("bizCode").asString().equals(code)) {
                return n;
            }
        }
        throw new AssertionError(code);
    }

    long audits(String action) {
        return jdbc.sql("SELECT COUNT(*) FROM operation_log WHERE action = ?")
                .param(action)
                .query(Long.class)
                .single();
    }

    static String totp(String secret) throws Exception {
        java.lang.reflect.Method m =
                Class.forName("com.yuanyuan.user.domain.Totp").getMethod("code", String.class, long.class);
        return (String) m.invoke(null, secret, java.time.Instant.now().getEpochSecond() / 30);
    }

    void enroll(Browser b, String email, String password) throws Exception {
        JsonNode first = body(b.send(
                "POST",
                "/api/admin/v1/auth/login",
                json.writeValueAsString(Map.of("email", email, "password", password))));
        assertOk(b.send(
                "POST",
                "/api/admin/v1/auth/mfa/enroll",
                "{\"enrollToken\":\"" + first.get("enrollToken").asString() + "\",\"totp\":\""
                        + totp(first.get("totpSecret").asString()) + "\"}"));
    }

    JsonNode created(String role, String name) throws Exception {
        String email = name + "." + UUID.randomUUID().toString().substring(0, 8) + "@example.test";
        JsonNode r = body(admin.send(
                "POST",
                "/api/admin/v1/system/accounts",
                json.writeValueAsString(Map.of("loginEmail", email, "name", name, "roleIds", List.of(role)))));
        ((tools.jackson.databind.node.ObjectNode) r).put("loginEmail", email);
        return r;
    }

    Browser signIn(JsonNode created) throws Exception {
        Browser b = new Browser();
        String initial = created.get("initialPassword").asString();
        enroll(b, created.get("loginEmail").asString(), initial);
        if (body(b.get("/api/admin/v1/session")).path("mustChangePassword").asBoolean()) {
            assertOk(b.send(
                    "POST",
                    "/api/admin/v1/auth/password",
                    json.writeValueAsString(
                            Map.of("currentPassword", initial, "newPassword", "Staff-" + UUID.randomUUID()))));
        }
        return b;
    }

    JsonNode body(HttpResponse<String> r) {
        assertThat(r.statusCode()).as(r.body()).isBetween(200, 299);
        return json.readTree(r.body());
    }

    void assertOk(HttpResponse<String> r) {
        assertThat(r.statusCode()).as(r.body()).isBetween(200, 299);
    }

    void assertError(HttpResponse<String> r, int status, String code) {
        assertThat(r.statusCode()).as(r.body()).isEqualTo(status);
        assertThat(r.body()).contains(code);
    }

    class Browser {
        final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        final HttpClient http = HttpClient.newBuilder()
                .cookieHandler(cookies)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

        HttpResponse<String> get(String path) throws Exception {
            return http.send(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> send(String method, String path, String body) throws Exception {
            if (xsrf() == null) {
                get("/api/buyer/v1/auth/providers");
            }
            return http.send(
                    HttpRequest.newBuilder(uri(path))
                            .header("Content-Type", "application/json")
                            .header("X-XSRF-TOKEN", xsrf())
                            .method(method, HttpRequest.BodyPublishers.ofString(body))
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
