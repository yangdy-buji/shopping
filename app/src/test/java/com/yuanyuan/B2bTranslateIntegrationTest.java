package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.b2b.api.BilingualList;
import com.yuanyuan.b2b.api.ListingAdminApi;
import com.yuanyuan.b2b.api.ListingAdminApi.TranslateDraft;
import com.yuanyuan.b2b.api.ListingAdminApi.TranslateListingCommand;
import com.yuanyuan.b2b.api.ListingContent;
import com.yuanyuan.b2b.api.SpecRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.config.application.DbFeatureFlags;
import java.util.List;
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

/** B2B 步 1 T8：商品文案 AI 翻译草稿，经真实网关（进程内 Claude 桩）：只回草稿、不写库、关闭或出错 B2B_AI_UNAVAILABLE。 */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class B2bTranslateIntegrationTest {

    static final ClaudeApiStub STUB = new ClaudeApiStub();

    static final String ANSWER = """
            {"title":"Custom enamel pins","shortText":"","description":"","badge":"","highlights":["Quote by artwork"],
             "tags":[],"useCases":"","specs":[{"name":"Material","value":"Zinc alloy"}],"customization":"",
             "customOptions":[],"packaging":[],"moq":"","sample":"","leadTime":"","documents":""}""";

    @DynamicPropertySource
    static void external(DynamicPropertyRegistry r) {
        r.add("ANTHROPIC_BASE_URL", STUB::baseUrl);
        r.add("ANTHROPIC_API_KEY_REF", () -> "env:T8_TEST_ANTHROPIC_KEY");
        r.add("T8_TEST_ANTHROPIC_KEY", () -> "sk-ant-t8-test-not-a-real-key");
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
    ListingAdminApi listings;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    DbFeatureFlags flags;

    @BeforeAll
    void aiOn() {
        setAi(true);
    }

    @AfterAll
    void stop() {
        STUB.close();
    }

    @BeforeEach
    void reset() {
        STUB.mode(ClaudeApiStub.Mode.OK);
        STUB.responder(body -> body.contains("translator for a B2B trade site") ? ANSWER.replace("\n", "") : null);
        setAi(true);
    }

    void setAi(boolean on) {
        jdbc.sql("UPDATE feature_flag SET enabled = ? WHERE flag_key = 'agent.ai'")
                .params(on ? 1 : 0)
                .update();
        flags.invalidate();
    }

    static ListingContent zh() {
        return new ListingContent(
                new Bilingual("", "定制珐琅徽章"),
                null,
                null,
                null,
                new BilingualList(List.of(), List.of("可按图稿报价")),
                null,
                null,
                List.of(new SpecRow(new Bilingual("", "材质"), new Bilingual("", "锌合金"))),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                50);
    }

    long rows(String table) {
        return jdbc.sql("SELECT COUNT(*) FROM " + table).query(Long.class).single();
    }

    @Test
    void draftIsReturnedWithoutWritingAnything() {
        long listingsBefore = rows("b2b_listing");
        long callsBefore = rows("agt_ai_call");
        TranslateDraft d = listings.translate(new TranslateListingCommand(zh(), "zh", "en", 7L));
        assertThat(d.content().title()).isEqualTo(new Bilingual("Custom enamel pins", ""));
        assertThat(d.content().highlights().en()).containsExactly("Quote by artwork");
        assertThat(d.content().specs().getFirst().value().en()).isEqualTo("Zinc alloy");
        assertThat(d.aiCallId()).isPositive();
        assertThat(rows("b2b_listing")).isEqualTo(listingsBefore);
        // 只有一条 AI 审计（网关写）；展示内容与关联表没有变化
        assertThat(rows("agt_ai_call")).isEqualTo(callsBefore + 1);
        String body = STUB.messageRequests().getLast().body();
        assertThat(body).contains("定制珐琅徽章").doesNotContain("moqQty").doesNotContain("50");
        assertThat(jdbc.sql("SELECT role, skill FROM agt_ai_call WHERE id = ?")
                        .param(d.aiCallId())
                        .query((rs, i) -> rs.getString(1) + "/" + rs.getString(2))
                        .single())
                .isEqualTo("editor/b2b.listing.translate");
    }

    @Test
    void aiTurnedOffIsUnavailable() {
        setAi(false);
        assertThatThrownBy(() -> listings.translate(new TranslateListingCommand(zh(), "zh", "en", 7L)))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("B2B_AI_UNAVAILABLE"));
    }

    @Test
    void modelErrorOrBadAnswerIsUnavailable() {
        STUB.mode(ClaudeApiStub.Mode.SERVER_ERROR);
        assertThatThrownBy(() -> listings.translate(new TranslateListingCommand(zh(), "zh", "en", 7L)))
                .isInstanceOf(BizException.class);
        STUB.mode(ClaudeApiStub.Mode.OK);
        // 多出一条列表项：长度与源不一致
        STUB.responder(body -> ANSWER.replace("\n", "").replace("[\"Quote by artwork\"]", "[\"a\",\"b\"]"));
        assertThatThrownBy(() -> listings.translate(new TranslateListingCommand(zh(), "zh", "en", 7L)))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("B2B_AI_UNAVAILABLE"));
    }
}
