package com.yuanyuan.b2b.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.SharedContainers;
import com.yuanyuan.SharedMySql;
import com.yuanyuan.b2b.api.B2bViewer;
import com.yuanyuan.b2b.api.ContactPrivacyApi;
import com.yuanyuan.b2b.api.InquiryApi;
import com.yuanyuan.b2b.api.InquiryApi.InquiryReceipt;
import com.yuanyuan.b2b.api.InquirySource;
import com.yuanyuan.b2b.api.InquiryType;
import com.yuanyuan.b2b.api.OpportunityAdminApi;
import com.yuanyuan.b2b.api.SubmitInquiryCommand;
import com.yuanyuan.chat.api.ChatBuyerApi;
import com.yuanyuan.chat.api.ChatBuyerApi.OpenCommand;
import com.yuanyuan.chat.api.ChatBuyerApi.Opened;
import com.yuanyuan.chat.api.ChatBuyerApi.SendCommand;
import com.yuanyuan.chat.api.ChatCaller;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.mysql.MySQLContainer;

/** 步 3 合并接线：b2b 的留存、匿名化、合并商机 → 聊天的全链路（事件异步）。 */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
class B2bChatRetentionIntegrationTest {

    static final Duration WAIT = Duration.ofSeconds(30);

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
    ContactAnonymizer anonymizer;

    @Autowired
    ContactPrivacyApi privacy;

    @Autowired
    InquiryApi inquiries;

    @Autowired
    OpportunityAdminApi opportunities;

    @Autowired
    ChatBuyerApi buyers;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PlatformTransactionManager txManager;

    /** @param opportunityId 商机 id */
    record Chat(long session, ChatCaller caller, long contact, String opportunityNo, long opportunityId) {}

    Chat chat() {
        Opened o = buyers.open(new ChatCaller(null, null), new OpenCommand("en", "/", null, List.of()));
        ChatCaller caller = new ChatCaller(o.newVisitorToken(), null);
        long id = o.session().id();
        say(caller, id);
        return card(id, caller);
    }

    void say(ChatCaller caller, long id) {
        buyers.send(caller, id, new SendCommand(UUID.randomUUID().toString(), "secret", null, null));
    }

    Chat card(long session, ChatCaller caller) {
        String u = UUID.randomUUID().toString().substring(0, 8);
        InquiryReceipt r = inquiries.submit(new SubmitInquiryCommand(
                UUID.randomUUID().toString(),
                InquirySource.CHAT,
                InquiryType.WHOLESALE,
                "Acme " + u,
                "Jane",
                "buyer." + u + "@acme-" + u + ".com",
                null,
                "United States",
                null,
                null,
                null,
                List.of(),
                List.of(),
                "en",
                null,
                Map.of(),
                "2026-11",
                null,
                session,
                "198.51.100.7"));
        // 提交的联系人与商机经事件记到会话上
        await().atMost(WAIT).until(() -> row(session).get("linked_contact_id") != null);
        Map<String, Object> q = jdbc.sql("SELECT contact_id, opportunity_id FROM b2b_inquiry WHERE inquiry_no = ?")
                .param(r.inquiryNo())
                .query()
                .singleRow();
        return new Chat(
                session,
                caller,
                ((Number) q.get("contact_id")).longValue(),
                r.opportunityNo(),
                ((Number) q.get("opportunity_id")).longValue());
    }

    Map<String, Object> row(long session) {
        return jdbc.sql("SELECT * FROM chat_session WHERE id = ?")
                .param(session)
                .query()
                .singleRow();
    }

    boolean cleared(long session) {
        return row(session).get("anonymized_at") != null
                && jdbc.sql("SELECT COUNT(*) FROM chat_message WHERE session_id = ? AND text_cipher IS NOT NULL")
                                .param(session)
                                .query(Long.class)
                                .single()
                        == 0;
    }

    void expire(Chat c) {
        jdbc.sql("UPDATE b2b_contact SET last_activity_at = UTC_TIMESTAMP(3) - INTERVAL 25 MONTH WHERE id = ?")
                .param(c.contact())
                .update();
        jdbc.sql("UPDATE b2b_opportunity SET last_activity_at = UTC_TIMESTAMP(3) - INTERVAL 25 MONTH WHERE id = ?")
                .param(c.opportunityId())
                .update();
    }

    /** 该联系人的 ContactAnonymized 都处理完了。 */
    void settled(Chat c) {
        await().atMost(WAIT)
                .until(() -> jdbc.sql("SELECT COUNT(*) FROM EVENT_PUBLICATION WHERE completion_date IS NULL"
                                        + " AND event_type LIKE '%ContactAnonymized' AND serialized_event LIKE ?")
                                .param("%" + c.contact() + "%")
                                .query(Long.class)
                                .single()
                        == 0);
    }

    <T> void tx(Runnable work) {
        new TransactionTemplate(txManager).executeWithoutResult(t -> work.run());
    }

    @Test
    void retentionReachesTheConversation() {
        Chat old = chat();
        Chat recent = chat();
        expire(old);
        anonymizer.retain();
        await().atMost(WAIT).until(() -> cleared(old.session()));
        assertThat(cleared(recent.session())).isFalse();
    }

    /** 聊天往来顺延联系人与商机：到期前说了一句话就不清。 */
    @Test
    void chattingPostponesRetention() {
        Chat c = chat();
        expire(c);
        jdbc.sql("UPDATE chat_session SET activity_on = NULL WHERE id = ?")
                .param(c.session())
                .update();
        say(c.caller(), c.session());
        await().atMost(WAIT)
                .until(() -> jdbc.sql("SELECT COUNT(*) FROM b2b_opportunity WHERE id = ? AND last_activity_at >"
                                        + " UTC_TIMESTAMP(3) - INTERVAL 1 DAY")
                                .param(c.opportunityId())
                                .query(Long.class)
                                .single()
                        == 1);
        anonymizer.retain();
        settled(c);
        assertThat(cleared(c.session())).isFalse();
    }

    /** 一条会话两个联系人提交过：留存只到期一人 → 留着；另一人也到期才清。手工匿名化其中一人照清。 */
    @Test
    void aSharedConversationSurvivesRetentionUntilTheLastContactExpires() {
        Chat a = chat();
        Chat b = card(a.session(), a.caller());
        assertThat(b.contact()).isNotEqualTo(a.contact());
        assertThat(b.opportunityId()).isEqualTo(a.opportunityId());
        expire(a);
        anonymizer.retain();
        assertThat(status(a.contact())).isEqualTo("ANONYMIZED");
        settled(a);
        assertThat(cleared(a.session())).isFalse();
        assertThat(status(b.contact())).isEqualTo("UNVERIFIED");
        expire(b);
        anonymizer.retain();
        await().atMost(WAIT).until(() -> cleared(a.session()));

        Chat c = chat();
        card(c.session(), c.caller());
        tx(() -> privacy.anonymize(c.contact()));
        await().atMost(WAIT).until(() -> cleared(c.session()));
    }

    /** 绑定在到期联系人名下、但由别人提交过询盘的会话：留存只解除归属。 */
    @Test
    void retentionOnlyReleasesABoundConversationThatSomeoneElseAlsoUsed() {
        Chat other = chat();
        Chat me = chat();
        jdbc.sql("UPDATE chat_session SET contact_id = ? WHERE id = ?")
                .params(me.contact(), other.session())
                .update();
        expire(me);
        anonymizer.retain();
        await().atMost(WAIT).until(() -> cleared(me.session()));
        settled(me);
        assertThat(row(other.session()).get("contact_id")).isNull();
        assertThat(cleared(other.session())).isFalse();
    }

    String status(long contact) {
        return jdbc.sql("SELECT status FROM b2b_contact WHERE id = ?")
                .param(contact)
                .query(String.class)
                .single();
    }

    /** 商机被合并：往来记到保留的一条，时间线也写在保留的一条；匿名化被并一方照样清到它的会话。 */
    @Test
    void mergedOpportunitiesKeepTheLinkToTheirConversations() {
        Chat merged = chat();
        Chat kept = chat();
        B2bViewer lead = new B2bViewer(1L, true);
        int version = jdbc.sql("SELECT version FROM b2b_opportunity WHERE id = ?")
                .param(kept.opportunityId())
                .query(Integer.class)
                .single();
        tx(() -> opportunities.merge(kept.opportunityNo(), version, merged.opportunityNo(), lead));
        jdbc.sql("UPDATE b2b_opportunity SET last_activity_at = UTC_TIMESTAMP(3) - INTERVAL 30 DAY WHERE id = ?")
                .param(kept.opportunityId())
                .update();
        jdbc.sql("UPDATE chat_session SET activity_on = NULL WHERE id = ?")
                .param(merged.session())
                .update();
        say(merged.caller(), merged.session());
        await().atMost(WAIT)
                .until(() -> jdbc.sql("SELECT COUNT(*) FROM b2b_opportunity WHERE id = ? AND last_activity_at >"
                                        + " UTC_TIMESTAMP(3) - INTERVAL 1 DAY")
                                .param(kept.opportunityId())
                                .query(Long.class)
                                .single()
                        == 1);
        buyers.close(merged.caller(), merged.session());
        await().atMost(WAIT)
                .until(() -> jdbc.sql("SELECT COUNT(*) FROM b2b_opportunity_event WHERE opportunity_id = ?"
                                        + " AND type = 'CHAT' AND ref_id = ?")
                                .params(kept.opportunityId(), merged.session())
                                .query(Long.class)
                                .single()
                        == 1);

        tx(() -> privacy.anonymize(merged.contact()));
        await().atMost(WAIT).until(() -> cleared(merged.session()));
        settled(merged);
        assertThat(cleared(kept.session())).isFalse();
    }
}
