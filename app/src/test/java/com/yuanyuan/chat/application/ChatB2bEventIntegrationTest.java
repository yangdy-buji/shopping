package com.yuanyuan.chat.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import com.yuanyuan.SharedContainers;
import com.yuanyuan.SharedMySql;
import com.yuanyuan.chat.api.ChatBuyerApi.OpenCommand;
import com.yuanyuan.chat.api.ChatBuyerApi.Opened;
import com.yuanyuan.chat.api.ChatBuyerApi.SendCommand;
import com.yuanyuan.chat.api.ChatCaller;
import com.yuanyuan.events.b2b.ContactAnonymized;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.modulith.events.IncompleteEventPublications;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.mysql.MySQLContainer;

/** 步 3 合并接线：ContactAnonymized 处理失败 → 登记保持未完成 → 补投做完；一条会话失败不耽误别的。 */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
class ChatB2bEventIntegrationTest {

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

    @MockitoSpyBean
    ChatPrivacy privacy;

    @Autowired
    ChatBuyerService buyers;

    @Autowired
    ApplicationEventPublisher events;

    @Autowired
    IncompleteEventPublications incomplete;

    @Autowired
    PlatformTransactionManager txManager;

    @Autowired
    JdbcClient jdbc;

    long session() {
        Opened o = buyers.open(new ChatCaller(null, null), new OpenCommand("en", "/", null, List.of()));
        buyers.send(
                new ChatCaller(o.newVisitorToken(), null),
                o.session().id(),
                new SendCommand(UUID.randomUUID().toString(), "secret", null, null));
        return o.session().id();
    }

    boolean cleared(long id) {
        return jdbc.sql("SELECT COUNT(*) FROM chat_message WHERE session_id = ? AND text_cipher IS NOT NULL")
                        .param(id)
                        .query(Long.class)
                        .single()
                == 0;
    }

    long open(String eventId) {
        return jdbc.sql("SELECT COUNT(*) FROM EVENT_PUBLICATION WHERE completion_date IS NULL"
                        + " AND serialized_event LIKE ?")
                .param("%" + eventId + "%")
                .query(Long.class)
                .single();
    }

    @Test
    void aFailedSessionIsRetriedByTheEventAndDoesNotBlockTheOthers() {
        long bad = session();
        long good = session();
        doThrow(new IllegalStateException("database hiccup")).when(privacy).anonymizeSession(eq(bad));
        String eventId = UUID.randomUUID().toString();
        long contact = System.nanoTime();
        new TransactionTemplate(txManager)
                .executeWithoutResult(t -> events.publishEvent(new ContactAnonymized(
                        eventId,
                        String.valueOf(contact),
                        Instant.now(),
                        contact,
                        List.of(bad, good),
                        ContactAnonymized.MANUAL,
                        "self.voyageseek.2b")));
        await().atMost(WAIT).until(() -> cleared(good));
        await().during(Duration.ofSeconds(1)).atMost(WAIT).until(() -> open(eventId) == 1 && !cleared(bad));

        reset(privacy);
        await().atMost(WAIT).pollInterval(Duration.ofSeconds(1)).until(() -> {
            incomplete.resubmitIncompletePublicationsOlderThan(Duration.ZERO);
            return cleared(bad) && open(eventId) == 0;
        });
        assertThat(cleared(good)).isTrue();
    }
}
