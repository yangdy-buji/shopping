package com.yuanyuan.app.b2b;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.SharedContainers;
import com.yuanyuan.SharedMySql;
import com.yuanyuan.agent.api.AiUsageApi;
import com.yuanyuan.agent.api.AiUsageApi.MonthOverview;
import com.yuanyuan.agent.api.AiUsageApi.MonthUsage;
import com.yuanyuan.agent.api.AiUsageApi.RoleUsage;
import com.yuanyuan.b2b.api.InquirySource;
import com.yuanyuan.b2b.api.OpportunityReportApi;
import com.yuanyuan.b2b.api.OpportunityReportApi.OpportunityStats;
import com.yuanyuan.b2b.api.OpportunityStatus;
import com.yuanyuan.chat.api.ChatReportApi;
import com.yuanyuan.chat.api.ChatReportApi.ChatStats;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.mysql.MySQLContainer;

/** B2B 步 4 T15：报表口径（各用例用各自的年份，互不影响）。 */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
class B2bReportIntegrationTest {

    static final AtomicLong IDS = new AtomicLong(7_700_000_000_000L);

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
    OpportunityReportApi opportunities;

    @Autowired
    ChatReportApi chats;

    @Autowired
    AiUsageApi usage;

    // ---------------------------------------------------------------- 商机

    long opportunity(LocalDateTime at, String queue, String source, String status, Integer firstMinutes) {
        long id = IDS.incrementAndGet();
        jdbc.sql("INSERT INTO b2b_opportunity (id, opportunity_no, contact_id, company_id, status, queue, type, source,"
                        + " market, first_followed_at, last_activity_at, created_at, updated_at)"
                        + " VALUES (?, ?, 1, 1, ?, ?, 'WHOLESALE', ?, 'US', ?, ?, ?, ?)")
                .params(
                        id,
                        "OPR" + id,
                        status,
                        queue,
                        source,
                        firstMinutes == null ? null : at.plusMinutes(firstMinutes),
                        at,
                        at,
                        at)
                .update();
        return id;
    }

    void moved(long opportunity, String from, String to, Long origin) {
        jdbc.sql(
                        "INSERT INTO b2b_opportunity_event (id, opportunity_id, origin_opportunity_id, type, actor_type,"
                                + " from_status, to_status, created_at) VALUES (?, ?, ?, 'STATUS', 'STAFF', ?, ?, UTC_TIMESTAMP(3))")
                .params(IDS.incrementAndGet(), opportunity, origin, from, to)
                .update();
    }

    static long current(OpportunityStats s, OpportunityStatus status) {
        return s.stages().stream()
                .filter(x -> x.status() == status)
                .findFirst()
                .orElseThrow()
                .current();
    }

    static List<Long> reached(OpportunityStats s) {
        return s.stages().stream().map(x -> x.reached()).toList();
    }

    @Test
    void theFunnelCountsWhatEachOpportunityReached() {
        LocalDateTime at = LocalDateTime.of(2019, 3, 1, 12, 0);
        Instant from = Instant.parse("2019-03-01T00:00:00Z");
        Instant to = Instant.parse("2019-04-01T00:00:00Z");
        opportunity(at, "SALES", "FORM", "NEW", null);
        long following = opportunity(at, "SALES", "FORM", "FOLLOWING", 10);
        // 报过价、后来丢单：到过 QUOTED
        long lost = opportunity(at, "SALES", "CHAT", "LOST", 20);
        moved(lost, "NEW", "QUOTED", null);
        moved(lost, "QUOTED", "LOST", null);
        // 跳级成交：前面各段都算到过
        long won = opportunity(at, "SALES", "CHAT", "WON", 60);
        moved(won, "NEW", "WON", null);
        // 成交后重开：不再算成交，原来到过的还算
        long reopened = opportunity(at, "SALES", "MANUAL", "FOLLOWING", 5);
        moved(reopened, "SAMPLING", "WON", null);
        moved(reopened, "WON", "FOLLOWING", null);
        // 并进来的时间线不算到保留的一条头上；被合并的不算
        moved(following, "QUOTED", "NEGOTIATING", 1L);
        long merged = opportunity(at, "SALES", "FORM", "INVALID", null);
        jdbc.sql("UPDATE b2b_opportunity SET merged_into = ? WHERE id = ?")
                .params(following, merged)
                .update();
        opportunity(at, "SALES", "FORM", "INVALID", null);
        opportunity(at, "OTHER", "FORM", "NEW", null);
        // 范围：含开始、不含结束
        opportunity(LocalDateTime.of(2019, 4, 1, 0, 0), "SALES", "FORM", "NEW", null);
        opportunity(LocalDateTime.of(2019, 2, 28, 23, 59), "SALES", "FORM", "NEW", null);

        OpportunityStats s = opportunities.stats(from, to);
        assertThat(s.total()).isEqualTo(6);
        assertThat(s.other()).isEqualTo(1);
        assertThat(s.lost()).isEqualTo(1);
        assertThat(s.invalid()).isEqualTo(1);
        assertThat(s.stages())
                .extracting(x -> x.status())
                .containsExactly(
                        OpportunityStatus.NEW,
                        OpportunityStatus.FOLLOWING,
                        OpportunityStatus.QUOTED,
                        OpportunityStatus.SAMPLING,
                        OpportunityStatus.NEGOTIATING,
                        OpportunityStatus.WON);
        assertThat(reached(s)).containsExactly(6L, 4L, 3L, 2L, 1L, 1L);
        assertThat(current(s, OpportunityStatus.FOLLOWING)).isEqualTo(2);
        assertThat(current(s, OpportunityStatus.WON)).isEqualTo(1);
        assertThat(s.sources())
                .filteredOn(x -> x.source() == InquirySource.CHAT)
                .singleElement()
                .satisfies(x -> {
                    assertThat(x.total()).isEqualTo(2);
                    assertThat(x.won()).isEqualTo(1);
                });
        // 首次响应：不含手工建的；10、20、60 分钟
        assertThat(s.firstResponse().responded()).isEqualTo(3);
        assertThat(s.firstResponse().medianSeconds()).isEqualTo(20 * 60);
        assertThat(s.firstResponse().p90Seconds()).isEqualTo(60 * 60);
        // NEW 那条；关闭的不算在等
        assertThat(s.firstResponse().waiting()).isEqualTo(1);
    }

    @Test
    void nothingInTheRangeIsZeroNotAnError() {
        Instant from = Instant.parse("2011-01-01T00:00:00Z");
        OpportunityStats s = opportunities.stats(from, from.plus(30, ChronoUnit.DAYS));
        assertThat(s.total()).isZero();
        assertThat(s.firstResponse().medianSeconds()).isNull();
        assertThat(chats.stats(from, from.plus(30, ChronoUnit.DAYS)))
                .isEqualTo(new ChatStats(0, 0, 0, 0, 0, 0, 0, 0, 0));
    }

    // ---------------------------------------------------------------- 聊天

    final LocalDateTime day = LocalDateTime.of(2018, 5, 1, 12, 0);

    long session(String status, Integer handoffRound, int buyerMessages) {
        long id = IDS.incrementAndGet();
        jdbc.sql("INSERT INTO chat_session (id, biz_code, status, language, buyer_msg_count, handoff_round,"
                        + " last_activity_at, anonymized_at, created_at, updated_at)"
                        + " VALUES (?, 'self.voyageseek.2b', ?, 'en', ?, ?, ?, ?, ?, ?)")
                .params(id, status, buyerMessages, handoffRound, day, day, day, day)
                .update();
        return id;
    }

    void event(long session, String type, String from, String to, String reason) {
        jdbc.sql("INSERT INTO chat_event (id, session_id, type, from_status, to_status, reason, actor_type, created_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, 'SYSTEM', ?)")
                .params(IDS.incrementAndGet(), session, type, from, to, reason, day)
                .update();
    }

    void message(long session, int seq, String sender) {
        jdbc.sql(
                        "INSERT INTO chat_message (id, session_id, seq, sender, language, created_at) VALUES (?, ?, ?, ?, 'en', ?)")
                .params(IDS.incrementAndGet(), session, seq, sender, day)
                .update();
    }

    long aiSession(String status, Integer handoffRound) {
        long s = session(status, handoffRound, 1);
        event(s, "STATUS", "NEW", "AI_ACTIVE", "BUYER_MESSAGE");
        message(s, 1, "BUYER");
        return s;
    }

    @Test
    void resolvedMeansAnsweredByAiAloneAndClosedWithNothingLeft() {
        // 1 解决
        long resolved = aiSession("CLOSED", null);
        message(resolved, 2, "AI");
        // 2 有回答、还开着
        long open = aiSession("AI_ACTIVE", null);
        message(open, 2, "AI");
        // 3 有回答，没有坐席也触发过转人工（状态没变）
        long asked = aiSession("CLOSED", 1);
        message(asked, 2, "AI");
        // 4 只有固定文案：不算回答
        long fixed = aiSession("CLOSED", null);
        message(fixed, 2, "AI");
        event(fixed, "AI_REVIEW", null, null, "FLAGGED");
        event(fixed, "AI_REVIEW", null, null, "FLAGGED");
        event(fixed, "AI", null, null, "BLOCKED");
        // 改一稿就过的：算拦下，不算固定文案
        event(resolved, "AI_REVIEW", null, null, "FLAGGED");
        event(open, "AI_REVIEW", null, null, "NO_VERDICT");
        // 不可用不是固定文案
        event(open, "AI", null, null, "TIMEOUT");
        // 5 关闭时没回完
        long unanswered = aiSession("CLOSED", null);
        message(unanswered, 2, "AI");
        event(unanswered, "FOLLOWUP", null, null, "UNANSWERED");
        event(unanswered, "FOLLOWUP", null, null, "CLEARED");
        // 6 AI 不可用转留言
        long failed = aiSession("MESSAGE_ONLY", null);
        event(failed, "STATUS", "AI_ACTIVE", "MESSAGE_ONLY", "AI_FAILED");
        event(failed, "FOLLOWUP", null, null, "MESSAGE_LEFT");
        // 7 坐席说过话、坐席走后 AI 接着答
        long mixed = aiSession("CLOSED", null);
        message(mixed, 2, "AI");
        message(mixed, 3, "AGENT");
        // 8 纯人工，不进 AI 的分母
        long human = session("CLOSED", null, 1);
        event(human, "STATUS", "NEW", "WAITING_HUMAN", "BUYER_MESSAGE");
        // 没说过话的不算
        session("NEW", null, 0);

        ChatStats s = chats.stats(Instant.parse("2018-05-01T00:00:00Z"), Instant.parse("2018-05-02T00:00:00Z"));
        assertThat(s).isEqualTo(new ChatStats(8, 7, 5, 1, 2, 2, 3, 1, 1));
    }

    // ---------------------------------------------------------------- AI 花费

    @Test
    void aRoleThatNeverSpentIsZeroAndAnExhaustedBudgetIsReported() {
        MonthUsage none = usage.month("t15-nobody");
        assertThat(none.spentUsd()).isZero();
        assertThat(none.limitUsd()).isNull();
        assertThat(none.exhausted()).isFalse();

        MonthUsage chat = usage.month("b2b-chat");
        assertThat(chat.limitUsd()).isPositive();
        jdbc.sql("INSERT INTO agt_ai_budget_month (month, scope, limit_usd, spent_usd, version, created_at, updated_at)"
                        + " VALUES (?, 'ROLE:b2b-chat', 50, 50, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))"
                        + " ON DUPLICATE KEY UPDATE spent_usd = 50")
                .param(chat.month())
                .update();
        try {
            assertThat(usage.month("b2b-chat"))
                    .satisfies(u -> assertThat(u.spentUsd()).isEqualByComparingTo("50"))
                    .satisfies(u -> assertThat(u.exhausted()).isTrue())
                    .satisfies(u -> assertThat(u.exhaustedScope()).isEqualTo("ROLE:b2b-chat"));
        } finally {
            jdbc.sql("DELETE FROM agt_ai_budget_month WHERE month = ? AND scope = 'ROLE:b2b-chat'")
                    .param(chat.month())
                    .update();
        }
    }

    /** 变更 5-#795：后台「AI 花费」总览读预算计量行，上限取当前配置；已配子预算但没花费的角色也列出，有花费没配子预算的列为不限。 */
    @Test
    void overviewListsTotalBudgetAndRoleSubBudgets() {
        String month = usage.month("b2b-chat").month();
        jdbc.sql("DELETE FROM agt_ai_budget_month WHERE month = ?").param(month).update();
        jdbc.sql(
                        "INSERT INTO agt_ai_budget_month (month, scope, limit_usd, spent_usd, version, created_at, updated_at) VALUES"
                                + " (?, 'TOTAL', 1, 12.50, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),"
                                + " (?, 'ROLE:b2b-chat', 1, 50, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),"
                                + " (?, 'ROLE:t795-cs', 0, 2.25, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .params(month, month, month)
                .update();
        try {
            MonthOverview o = usage.overview(List.of("selector", "b2b-chat"));
            assertThat(o.month()).isEqualTo(month);
            assertThat(o.spentUsd()).isEqualByComparingTo("12.50");
            // 上限取当前配置（迁移缺省 200），不取行里记的 limit_usd
            assertThat(o.budgetUsd()).isEqualByComparingTo("200");
            assertThat(o.exhausted()).isFalse();
            assertThat(o.roles()).extracting(RoleUsage::role).containsExactly("b2b-chat", "selector", "t795-cs");
            RoleUsage chat = o.roles().get(0);
            assertThat(chat.spentUsd()).isEqualByComparingTo("50");
            assertThat(chat.limitUsd()).isEqualByComparingTo("50");
            assertThat(chat.exhausted()).isTrue();
            RoleUsage selector = o.roles().get(1);
            assertThat(selector.spentUsd()).isZero();
            assertThat(selector.limitUsd()).isEqualByComparingTo("120");
            assertThat(selector.exhausted()).isFalse();
            RoleUsage other = o.roles().get(2);
            assertThat(other.limitUsd()).isNull();
            assertThat(other.exhausted()).isFalse();
        } finally {
            jdbc.sql("DELETE FROM agt_ai_budget_month WHERE month = ?")
                    .param(month)
                    .update();
        }
    }
}
