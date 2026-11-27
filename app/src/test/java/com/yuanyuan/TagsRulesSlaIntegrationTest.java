package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.config.api.ConfigError;
import com.yuanyuan.config.api.ExtDefinitionAdminApi;
import com.yuanyuan.config.api.ExtDefinitionQueryApi;
import com.yuanyuan.cs.api.BuyerCaseApi;
import com.yuanyuan.cs.api.CaseStatus;
import com.yuanyuan.cs.api.CaseSummaryView;
import com.yuanyuan.cs.api.CsSettingsApi;
import com.yuanyuan.cs.api.OpsCaseApi;
import com.yuanyuan.cs.api.Priority;
import com.yuanyuan.product.api.ComplianceRulesApi;
import com.yuanyuan.product.api.ComplianceRulesApi.RuleSetContent;
import com.yuanyuan.product.api.ComplianceRulesApi.WordRule;
import com.yuanyuan.product.api.EntityTagApi;
import com.yuanyuan.product.api.ProductError;
import com.yuanyuan.product.domain.listing.ContentRules;
import java.lang.reflect.Method;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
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
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.json.JsonMapper;

/**
 * 功能收尾 C（变更 iteration-5 #350–#389）：定义注册表与双人复核、实例标签物化与到期、规则打标、规则库种子与发布、巡检案件、工单超时升级、节假日计时、自动分派。MySQL + Redis，真实实现。
 * 下单链路（圈品、拆单、快照、作业指引、售后）在 {@code TradeChainIntegrationTest} Order 7。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class TagsRulesSlaIntegrationTest {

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

    static final long ALICE = 901L;
    static final long BOB = 902L;
    static final long OFFER = 77001L;
    static final long PRODUCT = 66001L;

    @Autowired
    ExtDefinitionAdminApi definitions;

    @Autowired
    ExtDefinitionQueryApi query;

    @Autowired
    EntityTagApi tags;

    @Autowired
    ComplianceRulesApi rules;

    @Autowired
    BuyerCaseApi buyerCases;

    @Autowired
    OpsCaseApi ops;

    @Autowired
    CsSettingsApi settings;

    @Autowired
    com.yuanyuan.product.api.OfferInternalApi offers;

    @Autowired
    com.yuanyuan.product.application.listing.ComplianceRuleBook ruleBook;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    ApplicationContext ctx;

    /** 直接建一个在售 offer + 产品（只测标签与巡检，不走上架前置条件）。 */
    void seedCatalog() {
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        if (jdbc.sql("SELECT COUNT(*) FROM offer WHERE id = ?")
                        .param(OFFER)
                        .query(Long.class)
                        .single()
                > 0) {
            return;
        }
        jdbc.sql(
                        "INSERT INTO category (id, parent_id, level, path, name, is_leaf, sort, status, deleted, version, created_at, updated_at)"
                                + " VALUES (5501, 0, 1, '/5501/', 'Tagged', 1, 0, 'ACTIVE', 0, 0, ?, ?)")
                .params(now, now)
                .update();
        jdbc.sql(
                        "INSERT INTO product_family (id, category_id, name, slug, variant_attr_ids, status, version, created_at, updated_at)"
                                + " VALUES (55011, 5501, 'F', 'f-tags', '[]', 'ACTIVE', 0, ?, ?)")
                .params(now, now)
                .update();
        jdbc.sql(
                        "INSERT INTO product (id, family_id, category_id, product_type, title, variant_key, slug, status, data_source, version, created_at, updated_at)"
                                + " VALUES (?, 55011, 5501, 'GOODS', 'The best cable', '', 'best-cable-tags', 'ACTIVE', 'PLATFORM', 0, ?, ?)")
                .params(PRODUCT, now, now)
                .update();
        jdbc.sql(
                        "INSERT INTO offer (id, seller_id, shop_id, product_id, family_id, seller_sku, item_condition, sale_mode,"
                                + " fulfillment_type, return_policy, status, content_review_status, created_via, version, created_at, updated_at)"
                                + " VALUES (?, 1, 1, ?, 55011, 'TAGS-1', 'NEW', 'IN_STOCK', 'PHYSICAL', '{}', 'ON_SHELF', 'APPROVED', 'FORM', 0, ?, ?)")
                .params(OFFER, PRODUCT, now, now)
                .update();
    }

    /**
     * 等 ExtDefinitionChanged 的监听器处理完（发布登记与定义变更同一事务写入，处理完才完结）。启用定义后商品模块会异步重算持有者并加
     * offer.version，不等它，机器慢时会落到下一条打标之后，版本断言读到多 1（门禁偶发，连带后面几条）。
     */
    void awaitDefinitionListeners() {
        await().atMost(Duration.ofSeconds(30))
                .until(() -> jdbc.sql("SELECT COUNT(*) FROM EVENT_PUBLICATION WHERE completion_date IS NULL"
                                        + " AND event_type LIKE '%ExtDefinitionChanged'")
                                .query(Long.class)
                                .single()
                        == 0L);
    }

    long capFlags() {
        return jdbc.sql("SELECT cap_flags FROM offer WHERE id = ?")
                .param(OFFER)
                .query(Long.class)
                .single();
    }

    @Test
    @Order(1)
    void seedDefinitionsAndCapabilityBitsAreThere() {
        assertThat(query.find("plat.no_search").orElseThrow().capabilities()).containsEntry("SEARCHABLE", false);
        assertThat(query.find("plat.packing_slip").orElseThrow().buyerVisible()).isTrue();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM ext_capability_bit")
                        .query(Long.class)
                        .single())
                .isEqualTo(4);
    }

    @Test
    @Order(2)
    void capabilityDefinitionsNeedASecondPerson() {
        var cmd = new ExtDefinitionAdminApi.DefineCommand(
                "plat.demo_hide",
                "TAG",
                "BOOL",
                null,
                Set.of("OFFER"),
                Set.of("OPS"),
                false,
                true,
                List.of(),
                Map.of("SHOW_PRICE", false),
                false,
                null,
                ALICE);
        definitions.define(cmd);
        int v = definitions.get("plat.demo_hide").version();
        assertThatThrownBy(() -> definitions.activate("plat.demo_hide", v, ALICE))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.errorCode()).isEqualTo(ConfigError.CONFIG_EXT_SAME_REVIEWER));
        definitions.activate("plat.demo_hide", v, BOB);
        awaitDefinitionListeners();
        // 启用后不能再改草稿
        assertThatThrownBy(() -> definitions.define(cmd)).isInstanceOf(BizException.class);
        // 版本不对冲突
        assertThatThrownBy(() -> definitions.deprecate("plat.demo_hide", v, BOB))
                .isInstanceOf(BizException.class);
    }

    @Test
    @Order(3)
    void tagsMaterializeAndCapabilityChangeRecomputesHolders() {
        seedCatalog();
        tags.tag(new EntityTagApi.TagCommand("OFFER", OFFER, "plat.demo_hide", "", "OPS", "", null, ALICE));
        assertThat(capFlags()).isEqualTo(8L);
        // 重复打标无变化，版本不动
        int version = jdbc.sql("SELECT version FROM offer WHERE id = ?")
                .param(OFFER)
                .query(Integer.class)
                .single();
        tags.tag(new EntityTagApi.TagCommand("OFFER", OFFER, "plat.demo_hide", "", "OPS", "", null, ALICE));
        assertThat(jdbc.sql("SELECT version FROM offer WHERE id = ?")
                        .param(OFFER)
                        .query(Integer.class)
                        .single())
                .isEqualTo(version);
        // 产品标对 offer 生效（拒绝优先）
        tags.tag(new EntityTagApi.TagCommand("PRODUCT", PRODUCT, "plat.no_search", "", "OPS", "", null, ALICE));
        assertThat(capFlags()).isEqualTo(9L);
        tags.untag(new EntityTagApi.UntagCommand("PRODUCT", PRODUCT, "plat.no_search", ALICE));
        assertThat(capFlags()).isEqualTo(8L);

        // 能力变更：提交人不能复核；通过后持有者异步重算
        int v = definitions.get("plat.demo_hide").version();
        definitions.proposeCapabilities("plat.demo_hide", Map.of("SEARCHABLE", false), v, ALICE);
        assertThatThrownBy(() -> definitions.approveCapabilities("plat.demo_hide", v + 1, ALICE))
                .isInstanceOf(BizException.class);
        definitions.approveCapabilities("plat.demo_hide", v + 1, BOB);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(capFlags()).isEqualTo(1L));

        // 不允许：未定义、不适用的实体、非法值
        assertThatThrownBy(() -> tags.tag(
                        new EntityTagApi.TagCommand("OFFER", OFFER, "plat.free_text", "", "OPS", "", null, ALICE)))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> tags.tag(new EntityTagApi.TagCommand(
                        "PRODUCT", PRODUCT, "plat.packing_slip", "GIFT", "OPS", "", null, ALICE)))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> tags.tag(new EntityTagApi.TagCommand(
                        "OFFER", OFFER, "plat.packing_slip", "NOPE", "OPS", "", null, ALICE)))
                .isInstanceOf(BizException.class);
        tags.untag(new EntityTagApi.UntagCommand("OFFER", OFFER, "plat.demo_hide", ALICE));
        assertThat(capFlags()).isZero();
    }

    @Test
    @Order(4)
    void capabilitiesEntryWritesTagsNotBits() throws Exception {
        var sellerApi = ctx.getBean(com.yuanyuan.product.api.OfferSellerApi.class);
        int version = jdbc.sql("SELECT version FROM offer WHERE id = ?")
                .param(OFFER)
                .query(Integer.class)
                .single();
        int next = sellerApi.updateCapabilities(
                1L, new com.yuanyuan.product.api.OfferSellerApi.UpdateCapabilitiesCommand(OFFER, true, true, version));
        assertThat(capFlags()).isEqualTo(9L);
        assertThat(tags.listTags("OFFER", OFFER))
                .extracting(EntityTagApi.TagView::code)
                .contains("plat.no_search", "plat.hide_price");
        sellerApi.updateCapabilities(
                1L, new com.yuanyuan.product.api.OfferSellerApi.UpdateCapabilitiesCommand(OFFER, false, false, next));
        assertThat(capFlags()).isZero();
    }

    /** V202612225202 的存量回填：测试库建库时 offer 是空的，这里对真实行再执行一遍那两条语句。 */
    @Test
    @Order(4)
    void migrationBackfillTurnsExistingBitsIntoTags() throws Exception {
        java.nio.file.Path file =
                java.nio.file.Path.of("..", "db", "migration", "V202612225202__product__entity_tag.sql");
        String sql = java.nio.file.Files.readString(file);
        String backfill = sql.substring(sql.indexOf("INSERT INTO entity_tag"));
        String[] statements = backfill.split(";\\s*\\n");
        assertThat(statements).hasSize(2);
        jdbc.sql("UPDATE offer SET cap_flags = 9, tags = NULL WHERE id = ?")
                .param(OFFER)
                .update();
        jdbc.sql(statements[0]).update();
        jdbc.sql(statements[1]).update();
        assertThat(tags.listTags("OFFER", OFFER))
                .extracting(EntityTagApi.TagView::code)
                .containsExactlyInAnyOrder("plat.no_search", "plat.hide_price");
        assertThat(jdbc.sql("SELECT tags FROM offer WHERE id = ?")
                        .param(OFFER)
                        .query(String.class)
                        .single())
                .contains("plat.no_search")
                .contains("plat.hide_price");
        // 回填后第一次撤标按标签重算，不丢另一位
        tags.untag(new EntityTagApi.UntagCommand("OFFER", OFFER, "plat.no_search", ALICE));
        assertThat(capFlags()).isEqualTo(8L);
        tags.untag(new EntityTagApi.UntagCommand("OFFER", OFFER, "plat.hide_price", ALICE));
        assertThat(capFlags()).isZero();
    }

    @Test
    @Order(5)
    void expiredTagsAreRemovedByTheSweep() throws Exception {
        tags.tag(new EntityTagApi.TagCommand(
                "OFFER", OFFER, "plat.no_search", "", "OPS", "", Instant.now().plusSeconds(3600), ALICE));
        assertThat(capFlags()).isEqualTo(1L);
        jdbc.sql("UPDATE entity_tag SET expire_at = ? WHERE entity_id = ?")
                .params(LocalDateTime.now(ZoneOffset.UTC).minusMinutes(1), OFFER)
                .update();
        Class<?> job = Class.forName("com.yuanyuan.product.application.offer.EntityTagJobs");
        Object bean = ctx.getAutowireCapableBeanFactory().createBean(job);
        Method m = job.getDeclaredMethod("expire");
        m.setAccessible(true);
        m.invoke(bean);
        assertThat(capFlags()).isZero();
        assertThat(tags.listTags("OFFER", OFFER)).isEmpty();
    }

    @Test
    @Order(6)
    void rulesTagMatchingProductsAndRemoveWhenTheyStopMatching() {
        var cond = new EntityTagApi.TagRuleCondition(List.of(5501L), List.of(), List.of());
        long id =
                tags.saveRule(new EntityTagApi.SaveTagRuleCommand(null, "plat.oversize", "", cond, true, null, ALICE));
        assertThat(tags.applyRules()).isEqualTo(1);
        assertThat(tags.listTags("PRODUCT", PRODUCT))
                .extracting(EntityTagApi.TagView::source)
                .containsExactly("RULE");
        assertThat(tags.applyRules()).isZero();
        // 空规则拒绝
        assertThatThrownBy(() -> tags.saveRule(new EntityTagApi.SaveTagRuleCommand(
                        null,
                        "plat.oversize",
                        "",
                        new EntityTagApi.TagRuleCondition(null, null, null),
                        true,
                        null,
                        ALICE)))
                .isInstanceOf(BizException.class);
        // 停用后撤掉
        tags.saveRule(new EntityTagApi.SaveTagRuleCommand(id, "plat.oversize", "", cond, false, 0, ALICE));
        assertThat(tags.applyRules()).isEqualTo(1);
        assertThat(tags.listTags("PRODUCT", PRODUCT)).isEmpty();
    }

    @Test
    @Order(10)
    void seedRuleSetIsTheBuiltinWordList() throws Exception {
        String json = jdbc.sql("SELECT content FROM compliance_rule_set WHERE rule_version = 1")
                .query(String.class)
                .single();
        JsonMapper m = JsonMapper.builder().build();
        assertThat(m.readValue(json, RuleSetContent.class)).isEqualTo(ContentRules.builtinContent());
        assertThat(rules.listRuleSets().getFirst().status()).isEqualTo("PUBLISHED");
    }

    @Test
    @Order(11)
    void publishingNeedsASecondPersonAndChangesTheRulesInUse() {
        List<WordRule> all = new ArrayList<>(ContentRules.builtinContent().rules());
        all.add(new WordRule("ops.cheap", "PROHIBITED", "WORD", "bargain bin"));
        RuleSetContent content =
                new RuleSetContent(all, ContentRules.builtinContent().capsAllowed(), List.of(), List.of());
        assertThatThrownBy(() -> rules.createDraft(
                        new RuleSetContent(List.of(new WordRule("x", "PROHIBITED", "REGEX", "(")), null, null, null),
                        null,
                        ALICE))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.errorCode()).isEqualTo(ProductError.PRODUCT_RULESET_INVALID));
        long id = rules.createDraft(content, "add a word", ALICE);
        int v = rules.getRuleSet(id).version();
        rules.submit(id, v, ALICE);
        assertThatThrownBy(() -> rules.approve(id, v + 1, ALICE))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.errorCode()).isEqualTo(ProductError.PRODUCT_RULESET_SAME_REVIEWER));
        rules.approve(id, v + 1, BOB);
        assertThat(rules.getRuleSet(id).status()).isEqualTo("PUBLISHED");
        assertThat(rules.listRuleSets().stream()
                        .filter(r -> r.ruleVersion() == 1)
                        .findFirst()
                        .orElseThrow()
                        .status())
                .isEqualTo("SUPERSEDED");
        // 甲编辑、乙提交，甲也不能复核
        long edited = rules.createDraft(null, null, BOB);
        rules.updateDraft(edited, content, "edit", rules.getRuleSet(edited).version(), ALICE);
        int ev = rules.getRuleSet(edited).version();
        rules.submit(edited, ev, BOB);
        assertThatThrownBy(() -> rules.approve(edited, ev + 1, ALICE))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.errorCode()).isEqualTo(ProductError.PRODUCT_RULESET_SAME_REVIEWER));
        rules.reject(edited, ev + 1, "no", 903L);
        // 再提交一个版本并驳回
        long rejected = rules.createDraft(null, null, ALICE);
        int rv = rules.getRuleSet(rejected).version();
        rules.submit(rejected, rv, ALICE);
        rules.reject(rejected, rv + 1, "no", BOB);
        assertThat(rules.getRuleSet(rejected).status()).isEqualTo("REJECTED");
    }

    @Test
    @Order(12)
    void inspectionOpensDedupesWhitelistsAndDelists() {
        seedCatalog();
        jdbc.sql("UPDATE compliance_inspection_case SET status = 'CLEARED'").update();
        // 标题 "The best cable" 命中内置违禁词
        assertThat(rules.scan()).isEqualTo(1);
        assertThat(rules.scan()).isZero(); // 同一组命中不重复开案
        var open = rules.listCases("OPEN", new PageQuery(1, 20)).items();
        assertThat(open).hasSize(1);
        var c = open.getFirst();
        assertThat(c.hits()).extracting(ComplianceRulesApi.InspectionHit::kind).contains("PROHIBITED");

        // 版本不对被拒
        assertThatThrownBy(() -> rules.delistCase(c.id(), c.version() + 5, "x", ALICE))
                .isInstanceOf(BizException.class);
        // 下架
        rules.delistCase(c.id(), c.version(), "policy", ALICE);
        assertThat(jdbc.sql("SELECT status FROM offer WHERE id = ?")
                        .param(OFFER)
                        .query(String.class)
                        .single())
                .isEqualTo("OFF_SHELF");
        // 重新上架且命中不变：重开
        jdbc.sql("UPDATE offer SET status = 'ON_SHELF' WHERE id = ?")
                .param(OFFER)
                .update();
        assertThat(rules.scan()).isEqualTo(1);
        var reopened = rules.listCases("OPEN", new PageQuery(1, 20)).items().getFirst();
        // 驳回：内容审核 REJECTED + 下架
        rules.rejectCase(reopened.id(), reopened.version(), "fix it", ALICE);
        assertThat(jdbc.sql("SELECT content_review_status FROM offer WHERE id = ?")
                        .param(OFFER)
                        .query(String.class)
                        .single())
                .isEqualTo("REJECTED");
        jdbc.sql("UPDATE offer SET status = 'ON_SHELF', content_review_status = 'APPROVED' WHERE id = ?")
                .param(OFFER)
                .update();
        assertThat(rules.scan()).isEqualTo(1);
        var again = rules.listCases("OPEN", new PageQuery(1, 20)).items().getFirst();
        // 白名单：以后不再开案，已有案件关闭
        rules.whitelistCase(again.id(), again.version(), "brand slogan", ALICE);
        assertThat(rules.listWhitelist(OFFER)).isNotEmpty();
        assertThat(rules.scan()).isZero();
        assertThat(rules.listCases("OPEN", new PageQuery(1, 20)).items()).isEmpty();
        // 改好后已处置的旧案不影响，新命中才开案
        jdbc.sql("UPDATE product SET title = 'A plain bargain bin cable' WHERE id = ?")
                .param(PRODUCT)
                .update();
        assertThat(rules.scan()).isEqualTo(1);
        jdbc.sql("UPDATE product SET title = 'A plain cable' WHERE id = ?")
                .param(PRODUCT)
                .update();
        assertThat(rules.scan()).isZero();
        assertThat(rules.listCases("CLEARED", new PageQuery(1, 50)).items()).isNotEmpty();
        assertThat(rules.listCases("OPEN", new PageQuery(1, 20)).items()).isEmpty();
    }

    // ---------------------------------------------------------------- 工单

    String inquiry(String subject) {
        return buyerCases
                .createInquiry(new BuyerCaseApi.CreateInquiryCommand(
                        "req-" + UUID.randomUUID(), 8101L, "OTHER", null, subject, "help please"))
                .caseNo();
    }

    int sweep() throws Exception {
        Class<?> type = Class.forName("com.yuanyuan.cs.application.CaseSlaService");
        Method m = type.getDeclaredMethod("sweep", int.class);
        m.setAccessible(true);
        return (int) m.invoke(ctx.getBean(type), 200);
    }

    /** 功能收尾 E（变更 iteration-5 #412）：规则库的配送默认值进商品快照，优先级 产品 > 规则库 > 类目；内容损坏退回上一份，发品校验不停摆。 */
    @Test
    @Order(13)
    void shipDefaultsReachTheOfferSnapshotAndCorruptRulesFallBack() {
        seedCatalog();
        // 种子 offer 的退货政策是 {}（只测标签与巡检时用不到）；商品快照要读
        jdbc.sql("UPDATE offer SET return_policy = ? WHERE id = ?")
                .params(
                        "{\"returnable\":true,\"returnDays\":30,\"buyerPaysReturnShipping\":false,\"policyVersion\":\"v1\"}",
                        OFFER)
                .update();
        ComplianceRulesApi.ShipDefault ship = new ComplianceRulesApi.ShipDefault(
                5501L, new com.yuanyuan.product.api.ShipRestriction(Set.of("CA"), true, false, null));
        long id = rules.createDraft(
                new RuleSetContent(
                        ContentRules.builtinContent().rules(),
                        ContentRules.builtinContent().capsAllowed(),
                        List.of(),
                        List.of(ship)),
                "ship default",
                ALICE);
        int v = rules.getRuleSet(id).version();
        rules.submit(id, v, ALICE);
        rules.approve(id, v + 1, BOB);
        var snapshot = offers.batchGetOfferSnapshot(List.of(OFFER)).getFirst();
        assertThat(snapshot.shipRestriction().blockedStates()).containsExactly("CA");
        assertThat(snapshot.shipRestriction().noPoBox()).isTrue();

        // 产品自己的限制优先
        jdbc.sql("UPDATE product SET ship_restriction = ? WHERE id = ?")
                .params("{\"blockedStates\":[\"TX\"],\"noPoBox\":false,\"noApoFpo\":false}", PRODUCT)
                .update();
        assertThat(offers.batchGetOfferSnapshot(List.of(OFFER))
                        .getFirst()
                        .shipRestriction()
                        .blockedStates())
                .containsExactly("TX");
        jdbc.sql("UPDATE product SET ship_restriction = NULL WHERE id = ?")
                .param(PRODUCT)
                .update();

        // 已发布内容被改坏：读取不报错，继续用上一份
        int published = ruleBook.currentVersion();
        assertThat(published).isGreaterThan(0);
        String good = jdbc.sql("SELECT content FROM compliance_rule_set WHERE status = 'PUBLISHED'")
                .query(String.class)
                .single();
        for (String corrupt : List.of(
                "{\"rules\":\"oops\"}", // 结构不对
                "{\"rules\":[{\"code\":\"x\",\"kind\":\"PROHIBITED\",\"matchType\":\"REGEX\",\"pattern\":\"(\"}]}")) { // 正则编译失败
            jdbc.sql("UPDATE compliance_rule_set SET content = ? WHERE status = 'PUBLISHED'")
                    .param(corrupt)
                    .update();
            ruleBook.invalidate();
            assertThat(ruleBook.current()).isNotNull();
            assertThat(ruleBook.currentVersion()).isEqualTo(published);
            assertThat(offers.batchGetOfferSnapshot(List.of(OFFER))
                            .getFirst()
                            .shipRestriction()
                            .blockedStates())
                    .containsExactly("CA");
        }
        jdbc.sql("UPDATE compliance_rule_set SET content = ? WHERE status = 'PUBLISHED'")
                .param(good)
                .update();
        ruleBook.invalidate();
    }

    @Test
    @Order(20)
    void overdueCaseEscalatesOncePerLevelAndStopsWhileWaitingOnRequester() throws Exception {
        String no = inquiry("late");
        LocalDateTime past = LocalDateTime.now(ZoneOffset.UTC).minusMinutes(5);
        jdbc.sql("UPDATE cs_case SET sla_first_response_at = ?, queue_code = 'COMPLAINT' WHERE case_no = ?")
                .params(past, no)
                .update();
        assertThat(sweep()).isGreaterThanOrEqualTo(1);
        assertThat(level(no)).isEqualTo(1);
        assertThat(sweep()).isZero(); // 间隔没到，不再升级
        assertThat(jdbc.sql("SELECT COUNT(*) FROM cs_case_event WHERE case_no = ? AND event_type = 'SLA_BREACHED'")
                        .param(no)
                        .query(Long.class)
                        .single())
                .isEqualTo(1);
        // 工作台待办
        assertThat(ops.queue(new OpsCaseApi.CaseQueueQuery(null, null, null, null, "ESCALATED", null, null))
                        .items())
                .extracting(CaseSummaryView::caseNo)
                .contains(no);

        // 过了再升级间隔：下一级；策略没有第 3 级就停
        jdbc.sql("UPDATE cs_case SET sla_escalated_at = ? WHERE case_no = ?")
                .params(LocalDateTime.now(ZoneOffset.UTC).minusHours(5), no)
                .update();
        assertThat(sweep()).isEqualTo(1);
        assertThat(level(no)).isEqualTo(2);
        jdbc.sql("UPDATE cs_case SET sla_escalated_at = ? WHERE case_no = ?")
                .params(LocalDateTime.now(ZoneOffset.UTC).minusHours(5), no)
                .update();
        assertThat(sweep()).isZero();

        // 等待买家期间不升级
        String waiting = inquiry("waiting");
        jdbc.sql(
                        "UPDATE cs_case SET sla_first_response_at = ?, sla_paused_at = ?, status = 'WAIT_REQUESTER' WHERE case_no = ?")
                .params(past, past, waiting)
                .update();
        assertThat(sweep()).isZero();
        assertThat(level(waiting)).isZero();

        // 只有一级的策略（GENERAL P3）升完不再升
        String oneLevel = inquiry("one level");
        jdbc.sql("UPDATE cs_case SET sla_resolve_at = ? WHERE case_no = ?")
                .params(past, oneLevel)
                .update();
        assertThat(sweep()).isEqualTo(1);
        jdbc.sql("UPDATE cs_case SET sla_escalated_at = ? WHERE case_no = ?")
                .params(LocalDateTime.now(ZoneOffset.UTC).minusHours(5), oneLevel)
                .update();
        assertThat(sweep()).isZero();
        assertThat(level(oneLevel)).isEqualTo(1);
    }

    int level(String caseNo) {
        return jdbc.sql("SELECT escalation_level FROM cs_case WHERE case_no = ?")
                .param(caseNo)
                .query(Integer.class)
                .single();
    }

    @Test
    @Order(21)
    void businessHoursPolicyCountsOnlyServiceTimeAndSkipsHolidays() {
        // 把 GENERAL 的 P2 策略改成服务时间计时、美东 8–20，节假日含明天，然后建单：截止不早于下一个工作窗口
        ops.saveQueue(
                new OpsCaseApi.QueueDto(
                        "GENERAL",
                        "咨询",
                        List.of("INQUIRY"),
                        "MANUAL",
                        Map.of("WEB", Map.of("zone", "America/New_York", "open", "08:00", "close", "08:01")),
                        true),
                ALICE);
        ops.saveSlaPolicy(
                new OpsCaseApi.SlaPolicyDto(
                        "GENERAL",
                        null,
                        Priority.P3,
                        "WEB",
                        5,
                        600,
                        true,
                        List.of(Map.of("level", 1, "notifyRole", "CS_LEAD"))),
                ALICE);
        String no = inquiry("hours");
        var first = jdbc.sql("SELECT sla_first_response_at FROM cs_case WHERE case_no = ?")
                .param(no)
                .query(LocalDateTime.class)
                .single();
        // 每天只有 1 分钟服务时间，5 分钟要跨 4 天以上（自然时间只要 5 分钟）
        assertThat(first).isAfter(LocalDateTime.now(ZoneOffset.UTC).plusDays(3));
        // 解决时限仍按自然时间（设计 §6：只有首次响应标注“服务时间内”）
        var resolve = jdbc.sql("SELECT sla_resolve_at FROM cs_case WHERE case_no = ?")
                .param(no)
                .query(LocalDateTime.class)
                .single();
        assertThat(resolve).isBefore(LocalDateTime.now(ZoneOffset.UTC).plusMinutes(601));
        settings.listQueues().stream()
                .filter(q -> q.code().equals("GENERAL"))
                .findFirst()
                .ifPresent(q -> assertThat(q.businessHours()).containsKey("WEB"));
    }

    @Test
    @Order(22)
    void autoAssignPicksAMemberAndSkipsManualQueues() throws Exception {
        long staff = jdbc.sql("SELECT id FROM admin_account ORDER BY id LIMIT 1")
                .query(Long.class)
                .single();
        String manual = inquiry("manual");
        Thread.sleep(200);
        assertThat(jdbc.sql("SELECT assignee_id FROM cs_case WHERE case_no = ?")
                        .param(manual)
                        .query(Long.class)
                        .optional())
                .isEmpty();

        settings.saveMembers("GENERAL", List.of(staff, 999999L), ALICE);
        ops.saveQueue(
                new OpsCaseApi.QueueDto("GENERAL", "咨询", List.of("INQUIRY"), "ROUND_ROBIN", Map.of(), true), ALICE);
        // 变更 iteration-5 #492：没人在线不分派，留在队列
        String waiting = inquiry("nobody-online");
        Thread.sleep(500);
        assertThat(jdbc.sql("SELECT assignee_id FROM cs_case WHERE case_no = ?")
                        .param(waiting)
                        .query(Long.class)
                        .optional())
                .isEmpty();
        assertThat(settings.heartbeat(staff)).isEqualTo("ONLINE");
        assertThat(settings.listMembers("GENERAL").stream()
                        .filter(x -> x.staffId() == staff)
                        .findFirst()
                        .orElseThrow()
                        .online())
                .isTrue();
        // 建单后事件监听异步分派；不存在的员工被跳过
        String auto = inquiry("auto");
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(jdbc.sql("SELECT assignee_id FROM cs_case WHERE case_no = ?")
                                .param(auto)
                                .query(Long.class)
                                .single())
                        .isEqualTo(staff));
        assertThat(jdbc.sql("SELECT status FROM cs_case WHERE case_no = ?")
                        .param(auto)
                        .query(String.class)
                        .single())
                .isEqualTo(CaseStatus.ASSIGNED.name());
        assertThat(settings.listMembers("GENERAL").stream()
                        .filter(m -> m.staffId() == staff)
                        .findFirst()
                        .orElseThrow()
                        .lastAssignedAt())
                .isNotNull();
        // 任务兜底：之前手工队列留下的 NEW 工单也被分派
        Class<?> type = Class.forName("com.yuanyuan.cs.application.CaseSlaService");
        Method m = type.getDeclaredMethod("assignPending", int.class);
        m.setAccessible(true);
        assertThat((int) m.invoke(ctx.getBean(type), 200)).isGreaterThanOrEqualTo(1);
        assertThat(jdbc.sql("SELECT assignee_id FROM cs_case WHERE case_no = ?")
                        .param(manual)
                        .query(Long.class)
                        .single())
                .isEqualTo(staff);
        assertThat(jdbc.sql("SELECT assignee_id FROM cs_case WHERE case_no = ?")
                        .param(waiting)
                        .query(Long.class)
                        .single())
                .as("有人上线后由任务接手")
                .isEqualTo(staff);
    }

    /** 变更 iteration-5 #491、#492：离开、心跳过期不分派；手动切回才分派；技能优先；心跳不改回手动状态；保存成员保留技能。 */
    @Test
    @Order(23)
    void autoAssignHonoursPresenceAndSkills() throws Exception {
        long staff = jdbc.sql("SELECT id FROM admin_account ORDER BY id LIMIT 1")
                .query(Long.class)
                .single();
        settings.setPresence(staff, "AWAY");
        assertThat(settings.heartbeat(staff)).as("心跳不改回离开").isEqualTo("AWAY");
        String away = inquiry("away");
        Thread.sleep(500);
        assertThat(assignee(away)).isEmpty();

        settings.setPresence(staff, "ONLINE");
        jdbc.sql("UPDATE cs_agent_presence SET last_heartbeat_at = DATE_SUB(UTC_TIMESTAMP(3), INTERVAL 10 MINUTE)"
                        + " WHERE staff_id = ?")
                .param(staff)
                .update();
        String stale = inquiry("stale");
        Thread.sleep(500);
        assertThat(assignee(stale)).as("心跳过期算离线").isEmpty();

        settings.heartbeat(staff);
        settings.saveMemberSkills("GENERAL", staff, List.of("INQUIRY", "INQUIRY"));
        settings.saveMembers("GENERAL", List.of(staff), ALICE);
        assertThat(settings.listMembers("GENERAL").getFirst().skills())
                .as("保存成员保留技能并去重")
                .containsExactly("INQUIRY");
        String skilled = inquiry("skilled");
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(assignee(skilled)).contains(staff));

        assertThatThrownBy(() -> settings.saveMemberSkills("GENERAL", staff, List.of("NOT_A_TYPE")))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> settings.setPresence(staff, "SLEEPING")).isInstanceOf(BizException.class);
        settings.saveMemberSkills("GENERAL", staff, List.of());
        assertThat(settings.listMembers("GENERAL").getFirst().skills()).isEmpty();
    }

    /** 变更 iteration-5 #493：建单落在高峰窗口内，首次响应与解决时限按倍数放宽（真实建单路径）。 */
    @Test
    @Order(26)
    void peakWindowRelaxesDeadlinesOfNewCases() {
        String normal = inquiry("before-peak");
        String today = java.time.LocalDate.now(java.time.ZoneId.of("America/Los_Angeles"))
                .toString();
        String original = jdbc.sql("SELECT config_value FROM sys_config WHERE config_key = 'cs.sla.peak'")
                .query(String.class)
                .single();
        setPeak("{\"multiplier\":3,\"windows\":[{\"from\":\"" + today + "\",\"to\":\"" + today + "\"}]}");
        try {
            String peak = inquiry("in-peak");
            java.util.function.Function<String, Long> resolveMinutes = no -> jdbc.sql(
                            "SELECT TIMESTAMPDIFF(MINUTE, created_at, sla_resolve_at) FROM cs_case WHERE case_no = ?")
                    .param(no)
                    .query(Long.class)
                    .single();
            long base = resolveMinutes.apply(normal);
            assertThat(base).isPositive();
            assertThat(resolveMinutes.apply(peak)).isBetween(base * 3 - 1, base * 3 + 1);
        } finally {
            setPeak(original);
        }
    }

    /**
     * 迁移预置的高峰窗口（cs.sla.peak，如 2026-11-27～11-30）落在执行当天时，所有新工单的时限都会被放宽，
     * 断言自然时间时限的用例随日期失败。每个用例前清空窗口、结束后恢复，只有高峰用例自己设置窗口。
     */
    private String seededPeak;

    @org.junit.jupiter.api.BeforeEach
    void clearSeededPeakWindows() {
        seededPeak = jdbc.sql("SELECT config_value FROM sys_config WHERE config_key = 'cs.sla.peak'")
                .query(String.class)
                .single();
        setPeak("{\"multiplier\":2,\"windows\":[]}");
    }

    @org.junit.jupiter.api.AfterEach
    void restoreSeededPeakWindows() {
        setPeak(seededPeak);
    }

    private void setPeak(String value) {
        int version = jdbc.sql("SELECT version FROM sys_config WHERE config_key = 'cs.sla.peak'")
                .query(Integer.class)
                .single();
        ctx.getBean(com.yuanyuan.config.api.ConfigAdminApi.class)
                .updateConfig(new com.yuanyuan.config.api.ConfigAdminApi.UpdateConfigCommand(
                        "cs.sla.peak", value, version, ALICE));
    }

    private void publish(Object event) {
        ctx.getBean(org.springframework.transaction.support.TransactionTemplate.class)
                .executeWithoutResult(st -> ctx.publishEvent(event));
    }

    private com.yuanyuan.events.product.ProductChanged productEvent(
            com.yuanyuan.events.product.ProductChangeType type) {
        return new com.yuanyuan.events.product.ProductChanged(
                java.util.UUID.randomUUID().toString(),
                String.valueOf(PRODUCT),
                java.time.Instant.now(),
                PRODUCT,
                0L,
                type,
                1,
                null,
                null);
    }

    /** 变更 iteration-5 #489：商品事件增量打标与撤标，判定与全量一致；停产、封禁不触发；手工标不覆盖。 */
    @Test
    @Order(24)
    void productEventsApplyTagRulesIncrementally() throws Exception {
        seedCatalog();
        tags.listTags("PRODUCT", PRODUCT)
                .forEach(t -> tags.untag(new EntityTagApi.UntagCommand("PRODUCT", PRODUCT, t.code(), ALICE)));
        var cond = new EntityTagApi.TagRuleCondition(List.of(5501L), List.of(), List.of());
        long id = tags.saveRule(
                new EntityTagApi.SaveTagRuleCommand(null, "plat.lithium_battery", "", cond, true, null, ALICE));
        publish(productEvent(com.yuanyuan.events.product.ProductChangeType.RETIRED));
        Thread.sleep(500);
        assertThat(tags.listTags("PRODUCT", PRODUCT)).as("停产不触发").isEmpty();

        publish(productEvent(com.yuanyuan.events.product.ProductChangeType.EDITED));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(tags.listTags("PRODUCT", PRODUCT))
                        .extracting(EntityTagApi.TagView::source)
                        .containsExactly("RULE"));

        tags.saveRule(new EntityTagApi.SaveTagRuleCommand(id, "plat.lithium_battery", "", cond, false, 0, ALICE));
        publish(productEvent(com.yuanyuan.events.product.ProductChangeType.EDITED));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(
                        () -> assertThat(tags.listTags("PRODUCT", PRODUCT)).isEmpty());

        // 手工打的同 code：规则命中也不覆盖，不再命中也不撤
        tags.tag(new EntityTagApi.TagCommand("PRODUCT", PRODUCT, "plat.lithium_battery", "", "OPS", "", null, ALICE));
        tags.saveRule(new EntityTagApi.SaveTagRuleCommand(id, "plat.lithium_battery", "", cond, true, 1, ALICE));
        publish(productEvent(com.yuanyuan.events.product.ProductChangeType.ACTIVATED));
        Thread.sleep(500);
        assertThat(tags.listTags("PRODUCT", PRODUCT))
                .extracting(EntityTagApi.TagView::source)
                .containsExactly("OPS");
        tags.saveRule(new EntityTagApi.SaveTagRuleCommand(id, "plat.lithium_battery", "", cond, false, 2, ALICE));
        tags.untag(new EntityTagApi.UntagCommand("PRODUCT", PRODUCT, "plat.lithium_battery", ALICE));
    }

    /** 变更 iteration-5 #490：上架、编辑产品触发增量巡检；只改标签不触发；已下架的不巡检。 */
    @Test
    @Order(25)
    void offerAndProductEventsInspectIncrementally() throws Exception {
        seedCatalog();
        jdbc.sql("UPDATE compliance_inspection_case SET status = 'CLEARED'").update();
        jdbc.sql("DELETE FROM compliance_whitelist").update();
        // 前面的用例改过标题；这个标题命中内置违禁词
        jdbc.sql("UPDATE product SET title = 'The best cable' WHERE id = ?")
                .param(PRODUCT)
                .update();
        jdbc.sql("UPDATE offer SET status = 'ON_SHELF' WHERE id = ?")
                .param(OFFER)
                .update();
        publish(new com.yuanyuan.events.product.OfferChanged(
                java.util.UUID.randomUUID().toString(),
                String.valueOf(OFFER),
                java.time.Instant.now(),
                OFFER,
                PRODUCT,
                1L,
                com.yuanyuan.events.product.OfferChangeType.EDITED,
                "GOODS",
                com.yuanyuan.common.model.FulfillmentType.PHYSICAL,
                false,
                java.util.Set.of("tags", "capFlags"),
                1,
                null));
        Thread.sleep(500);
        assertThat(rules.listCases("OPEN", new PageQuery(1, 20)).items())
                .as("打标不触发")
                .isEmpty();

        publish(new com.yuanyuan.events.product.OfferChanged(
                java.util.UUID.randomUUID().toString(),
                String.valueOf(OFFER),
                java.time.Instant.now(),
                OFFER,
                PRODUCT,
                1L,
                com.yuanyuan.events.product.OfferChangeType.ON_SHELF,
                "GOODS",
                com.yuanyuan.common.model.FulfillmentType.PHYSICAL,
                false,
                java.util.Set.of(),
                1,
                null));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(
                                rules.listCases("OPEN", new PageQuery(1, 20)).items())
                        .hasSize(1));

        jdbc.sql("UPDATE compliance_inspection_case SET status = 'CLEARED'").update();
        publish(productEvent(com.yuanyuan.events.product.ProductChangeType.EDITED));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(
                                rules.listCases("OPEN", new PageQuery(1, 20)).items())
                        .hasSize(1));
        jdbc.sql("UPDATE compliance_inspection_case SET status = 'CLEARED'").update();
    }

    private java.util.Optional<Long> assignee(String caseNo) {
        return jdbc.sql("SELECT assignee_id FROM cs_case WHERE case_no = ?")
                .param(caseNo)
                .query(Long.class)
                .optional();
    }

    @Test
    @Order(30)
    void todoCountsCoverTheNewTypes() {
        var counts = ctx.getBeansOfType(com.yuanyuan.common.todo.TodoCountApi.class).values().stream()
                .flatMap(a -> a.types().stream())
                .toList();
        assertThat(counts).contains("INSPECTION_CASE_OPEN", "RULESET_PENDING_REVIEW", "CASE_ESCALATED");
    }
}
