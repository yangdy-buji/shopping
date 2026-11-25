package com.yuanyuan.chat.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.SharedContainers;
import com.yuanyuan.SharedMySql;
import com.yuanyuan.chat.api.ChatAgentApi;
import com.yuanyuan.chat.api.ChatAgentSessionView;
import com.yuanyuan.chat.api.ChatBuyerApi.OpenCommand;
import com.yuanyuan.chat.api.ChatBuyerApi.Opened;
import com.yuanyuan.chat.api.ChatBuyerApi.SendCommand;
import com.yuanyuan.chat.api.ChatCaller;
import com.yuanyuan.chat.api.ChatContactDirectory;
import com.yuanyuan.chat.api.ChatError;
import com.yuanyuan.chat.api.ChatMessageView;
import com.yuanyuan.chat.api.ChatPresenceApi;
import com.yuanyuan.chat.api.ChatPresenceApi.BusinessHoursSetting;
import com.yuanyuan.chat.api.ChatPresenceApi.DayHours;
import com.yuanyuan.chat.api.ChatPresenceStatus;
import com.yuanyuan.chat.api.ChatPrivacyApi;
import com.yuanyuan.chat.api.ChatSender;
import com.yuanyuan.chat.api.ChatSessionQueryApi;
import com.yuanyuan.chat.api.ChatSessionQueryApi.DeskQueue;
import com.yuanyuan.chat.api.ChatSessionQueryApi.SessionFilter;
import com.yuanyuan.chat.api.ChatSessionStatus;
import com.yuanyuan.chat.api.ChatSessionView;
import com.yuanyuan.chat.api.ChatSystemCode;
import com.yuanyuan.chat.domain.ChatAiAvailability;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.ErrorCode;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.events.chat.ChatActivity;
import com.yuanyuan.events.chat.ChatHandoffRequested;
import com.yuanyuan.events.chat.ChatSessionClosed;
import com.yuanyuan.user.api.AdminAccountApi;
import com.yuanyuan.user.api.AdminAccountApi.CreateAccountCommand;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** B2B 步 3 T11：聊天领域（真实 MySQL 与 SMTP）——路由、到期处理、归属、幂等与并发、密文、邮件去重、匿名化与留存。 */
@SpringBootTest(
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "shop.b2b.site-url=https://site.example.test/",
            "shop.admin.base-url=https://admin.example.test"
        })
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ChatIntegrationTest {

    static final long SALES_ROLE = 32L;

    @SuppressWarnings("resource")
    static final GenericContainer<?> MAILPIT = SharedContainers.mailpit();

    @DynamicPropertySource
    static void mail(DynamicPropertyRegistry r) {
        MAILPIT.start();
        r.add("spring.mail.host", MAILPIT::getHost);
        r.add("spring.mail.port", () -> MAILPIT.getMappedPort(1025));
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

        @Bean
        @Primary
        FakeAi fakeAi() {
            return new FakeAi();
        }

        @Bean
        @Primary
        Contacts testContacts() {
            return new Contacts();
        }

        @Bean
        Published published() {
            return new Published();
        }
    }

    static class FakeAi implements ChatAiAvailability {
        volatile boolean on;

        @Override
        public boolean available() {
            return on;
        }
    }

    static class Contacts implements ChatContactDirectory {
        final Map<Long, ContactAddress> addresses = new ConcurrentHashMap<>();
        final Set<Long> gone = ConcurrentHashMap.newKeySet();

        @Override
        public Optional<ContactAddress> find(long contactId) {
            if (gone.contains(contactId)) {
                return Optional.empty();
            }
            return Optional.of(addresses.getOrDefault(contactId, new ContactAddress(null, "en-US", null, false)));
        }
    }

    static class Published {
        final List<DomainEvent> events = new CopyOnWriteArrayList<>();

        @EventListener
        void on(ChatSessionClosed e) {
            events.add(e);
        }

        @EventListener
        void on(ChatActivity e) {
            events.add(e);
        }

        @EventListener
        void on(ChatHandoffRequested e) {
            events.add(e);
        }

        <T extends DomainEvent> List<T> of(Class<T> type, long sessionId) {
            return events.stream()
                    .filter(type::isInstance)
                    .map(type::cast)
                    .filter(e -> e.bizNo().equals(Long.toString(sessionId)))
                    .toList();
        }
    }

    @Autowired
    ChatBuyerService buyers;

    @Autowired
    ChatAgentApi agents;

    @Autowired
    ChatPresenceApi presence;

    @Autowired
    ChatSessionQueryApi queries;

    @Autowired
    ChatPrivacyApi privacyApi;

    @Autowired
    ChatPrivacy privacy;

    @Autowired
    ChatRoute route;

    @Autowired
    ChatMails mails;

    @Autowired
    ChatSettings settings;

    @Autowired
    ChatTime time;

    @Autowired
    ChatTodoCounts todos;

    @Autowired
    FakeAi ai;

    @Autowired
    Contacts contacts;

    @Autowired
    Published published;

    @Autowired
    AdminAccountApi accounts;

    @Autowired
    SecretCipher cipher;

    @Autowired
    JdbcClient jdbc;

    final JsonMapper json = JsonMapper.builder().build();
    final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void nobodyOnline() {
        ai.on = false;
        jdbc.sql("DELETE FROM chat_agent_presence").update();
        // 前面用例留下的待发邮件不混进来
        jdbc.sql("UPDATE chat_session SET followup_mail_due = NULL").update();
        jdbc.sql("UPDATE admin_account SET status = 'DISABLED' WHERE login_email LIKE 'chat.%@staff.example.test'")
                .update();
    }

    // ---------------------------------------------------------------- 辅助

    record Visitor(String token, long session, Long contact) {
        ChatCaller caller() {
            return new ChatCaller(token, contact);
        }

        ChatCaller as(Long contactId) {
            return new ChatCaller(token, contactId);
        }
    }

    /** 登录：绑定并换发凭证。 */
    Visitor signIn(Visitor v, long contactId) {
        String token = buyers.identify(v.as(contactId)).newVisitorToken();
        assertThat(token).isNotNull().isNotEqualTo(v.token());
        return new Visitor(token, v.session(), contactId);
    }

    /** 登出：同一个凭证，匿名。 */
    static Visitor signOut(Visitor v) {
        return new Visitor(v.token(), v.session(), null);
    }

    Visitor visitor() {
        Opened o = buyers.open(new ChatCaller(null, null), open("en"));
        return new Visitor(o.newVisitorToken(), o.session().id(), null);
    }

    static OpenCommand open(String language) {
        return new OpenCommand(language, "/products/enamel-pins?email=a@b.com", "enamel-pins", List.of("enamel-pins"));
    }

    static SendCommand msg(String text) {
        return new SendCommand(UUID.randomUUID().toString(), text, null, null);
    }

    ChatMessageView say(Visitor v, String text) {
        return buyers.send(v.caller(), v.session(), msg(text));
    }

    ChatSessionView session(Visitor v) {
        return buyers.session(v.caller(), v.session());
    }

    List<String> transcript(Visitor v) {
        return buyers.messages(v.caller(), v.session(), 0, 100).items().stream()
                .map(m -> m.systemCode() == null
                        ? m.sender().name()
                        : m.systemCode().name())
                .toList();
    }

    record Agent(long id, String email) {}

    Agent agent() {
        String email = "chat." + UUID.randomUUID().toString().substring(0, 8) + "@staff.example.test";
        long id = accounts.createAccount(new CreateAccountCommand(email, "Li Lei", Set.of(SALES_ROLE), 1L))
                .accountId();
        jdbc.sql("UPDATE admin_account SET status = 'ACTIVE' WHERE id = ?")
                .param(id)
                .update();
        return new Agent(id, email);
    }

    Agent online() {
        Agent a = agent();
        presence.setStatus(a.id(), ChatPresenceStatus.ONLINE);
        return a;
    }

    void offline(Agent a) {
        jdbc.sql("UPDATE chat_agent_presence SET heartbeat_at = heartbeat_at - INTERVAL 91 SECOND WHERE agent_id = ?")
                .param(a.id())
                .update();
    }

    /** 把会话上的时间列往前挪。 */
    void back(Visitor v, String column, long seconds) {
        jdbc.sql("UPDATE chat_session SET " + column + " = " + column + " - INTERVAL " + seconds
                        + " SECOND WHERE id = ?")
                .param(v.session())
                .update();
    }

    Map<String, Object> row(Visitor v) {
        return jdbc.sql("SELECT * FROM chat_session WHERE id = ?")
                .param(v.session())
                .query()
                .singleRow();
    }

    static void failsWith(ErrorCode code, ThrowingCallable call) {
        assertThatThrownBy(call)
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo(code.code()));
    }

    static <T> List<T> parallel(int n, Callable<T> work) throws Exception {
        try (ExecutorService pool = Executors.newFixedThreadPool(n)) {
            List<Future<T>> fs =
                    IntStream.range(0, n).mapToObj(i -> pool.submit(work)).toList();
            List<T> out = new ArrayList<>();
            for (Future<T> f : fs) {
                out.add(f.get(30, TimeUnit.SECONDS));
            }
            return out;
        }
    }

    // ---------------------------------------------------------------- 路由

    @Test
    void withoutAgentsOrAiTheSessionTakesMessagesAndAsksForContactOnce() {
        Visitor v = visitor();
        assertThat(session(v).status()).isEqualTo(ChatSessionStatus.NEW);
        say(v, "hello");
        assertThat(session(v).status()).isEqualTo(ChatSessionStatus.MESSAGE_ONLY);
        assertThat(session(v).showContactCard()).isTrue();
        assertThat(transcript(v)).containsExactly("BUYER", "NO_AGENT", "MESSAGE_SAVED");
        assertThat(row(v).get("followup_reason")).isEqualTo("MESSAGE_LEFT");

        // 卡片只弹一次，5 条消息后没提交再弹；“已保存”不重复
        for (int i = 0; i < 4; i++) {
            say(v, "more " + i);
            assertThat(session(v).showContactCard()).as("round %s", i).isFalse();
        }
        say(v, "again");
        assertThat(session(v).showContactCard()).isTrue();
        assertThat(transcript(v)).filteredOn("MESSAGE_SAVED"::equals).hasSize(1);
        List<ChatHandoffRequested> events = published.of(ChatHandoffRequested.class, v.session());
        assertThat(events).isEmpty();
    }

    @Test
    void aNewSessionGoesToTheQueueWhenAnAgentIsFreeAndTimesOutToMessages() {
        Agent a = online();
        Visitor v = visitor();
        // 没有消息不进队列
        assertThat(queries.desk(DeskQueue.WAITING, a.id(), new PageQuery(1, 100))
                        .items())
                .noneMatch(s -> s.id() == v.session());
        say(v, "hello");
        assertThat(session(v).status()).isEqualTo(ChatSessionStatus.WAITING_HUMAN);
        assertThat(queries.desk(DeskQueue.WAITING, a.id(), new PageQuery(1, 100))
                        .items())
                .anyMatch(s -> s.id() == v.session());
        assertThat(published.of(ChatHandoffRequested.class, v.session()))
                .singleElement()
                .satisfies(e -> {
                    assertThat(e.queued()).isTrue();
                    assertThat(e.reason()).isEqualTo("NEW_SESSION");
                });

        route.runOnce();
        assertThat(session(v).status()).isEqualTo(ChatSessionStatus.WAITING_HUMAN);
        back(v, "wait_deadline_at", 61);
        route.runOnce();
        assertThat(session(v).status()).isEqualTo(ChatSessionStatus.MESSAGE_ONLY);
        assertThat(row(v).get("auto_hold_until")).isNotNull();
        route.runOnce();
        assertThat(transcript(v)).containsExactly("BUYER", "WAITING", "NO_AGENT", "MESSAGE_SAVED");

        // 坐席还在线：下一条消息重新进队列
        say(v, "still here");
        assertThat(session(v).status()).isEqualTo(ChatSessionStatus.WAITING_HUMAN);
    }

    @Test
    void whenEveryAgentGoesOfflineTheQueueIsNotPretended() {
        Agent a = online();
        Visitor v = visitor();
        say(v, "hello");
        offline(a);
        assertThat(presence.humanOnline()).isFalse();
        route.runOnce();
        assertThat(session(v).status()).isEqualTo(ChatSessionStatus.MESSAGE_ONLY);
    }

    @Test
    void anOverdueWaitIsSettledWhenTheBuyerWritesEvenIfTheJobHasNotRun() {
        Agent a = online();
        Visitor v = visitor();
        say(v, "hello");
        back(v, "wait_deadline_at", 61);
        offline(a);
        say(v, "anyone?");
        assertThat(session(v).status()).isEqualTo(ChatSessionStatus.MESSAGE_ONLY);
    }

    @Test
    void withAiTheSessionIsAnsweredByAiAndHandoffQueuesOnlyWithAFreeAgent() {
        ai.on = true;
        Visitor v = visitor();
        say(v, "hello");
        assertThat(session(v).status()).isEqualTo(ChatSessionStatus.AI_ACTIVE);
        assertThat(transcript(v)).containsExactly("BUYER");

        ChatSessionView noAgent = buyers.handoff(v.caller(), v.session());
        assertThat(noAgent.status()).isEqualTo(ChatSessionStatus.AI_ACTIVE);
        assertThat(noAgent.showContactCard()).isTrue();

        Agent a = online();
        assertThat(buyers.handoff(v.caller(), v.session()).status()).isEqualTo(ChatSessionStatus.WAITING_HUMAN);
        back(v, "wait_deadline_at", 61);
        route.runOnce();
        assertThat(session(v).status()).isEqualTo(ChatSessionStatus.AI_ACTIVE);
        assertThat(transcript(v)).endsWith("AI_TAKEOVER");

        // 接管后 AI 停止；AI 关掉后留言
        agents.takeOver(v.session(), a.id());
        assertThat(session(v).status()).isEqualTo(ChatSessionStatus.HUMAN_ACTIVE);
        assertThat(session(v).agentName()).isEqualTo("Li Lei");
        ai.on = false;
        say(v, "question");
        back(v, "unanswered_since", 301);
        route.runOnce();
        assertThat(session(v).status()).as("坐席在线就不算离开").isEqualTo(ChatSessionStatus.HUMAN_ACTIVE);
        offline(a);
        route.runOnce();
        assertThat(session(v).status()).isEqualTo(ChatSessionStatus.MESSAGE_ONLY);
        assertThat(session(v).agentName()).isNull();
        assertThat(transcript(v)).containsSubsequence("AGENT_LEFT", "NO_AGENT", "MESSAGE_SAVED");
    }

    @Test
    void askingForAPersonTwiceWithoutANewMessageIsNotRepeated() {
        ai.on = true;
        Visitor v = visitor();
        say(v, "hello");
        for (int i = 0; i < 3; i++) {
            buyers.handoff(v.caller(), v.session());
        }
        assertThat(transcript(v)).containsExactly("BUYER", "NO_AGENT");
        assertThat(published.of(ChatHandoffRequested.class, v.session())).hasSize(1);
        assertThat(session(v).showContactCard()).isTrue();
        say(v, "again");
        buyers.handoff(v.caller(), v.session());
        assertThat(transcript(v)).containsExactly("BUYER", "NO_AGENT", "BUYER", "NO_AGENT");
        online();
        assertThat(buyers.handoff(v.caller(), v.session()).status()).isEqualTo(ChatSessionStatus.WAITING_HUMAN);
    }

    /** 读时判定：任务还没跑到，读会话、读消息、当前会话看到的都是到期后的状态；接起同样。 */
    @Test
    void readsAndAcceptSettleWhatIsOverdue() {
        Agent a = online();
        for (int i = 0; i < 4; i++) {
            Visitor v = visitor();
            say(v, "hello");
            back(v, "wait_deadline_at", 61);
            switch (i) {
                case 0 -> assertThat(session(v).status()).isEqualTo(ChatSessionStatus.MESSAGE_ONLY);
                case 1 ->
                    assertThat(buyers.messages(v.caller(), v.session(), 1, 10).items())
                            .extracting(ChatMessageView::systemCode)
                            .contains(ChatSystemCode.NO_AGENT);
                case 2 ->
                    assertThat(buyers.current(v.caller()).orElseThrow().status())
                            .isEqualTo(ChatSessionStatus.MESSAGE_ONLY);
                default -> failsWith(ChatError.CHAT_CONFLICT, () -> agents.accept(v.session(), a.id()));
            }
            // 接起被拒也不回滚到期处理
            assertThat(row(v).get("status")).isEqualTo("MESSAGE_ONLY");
        }
    }

    /** 接起、等待超时、买家关闭同时发生：结果是其中一种合法顺序，序号连续，状态与留痕一致。 */
    @Test
    void acceptTimeoutAndBuyerCloseTogetherLeaveAConsistentSession() throws Exception {
        Agent a = online();
        for (int round = 0; round < 10; round++) {
            Visitor v = visitor();
            say(v, "hello");
            back(v, "wait_deadline_at", 61);
            var work = new java.util.concurrent.ConcurrentLinkedQueue<Runnable>(List.of(
                    () -> agents.accept(v.session(), a.id()),
                    () -> agents.takeOver(v.session(), a.id()),
                    route::runOnce,
                    () -> buyers.close(v.caller(), v.session())));
            parallel(4, () -> {
                try {
                    work.poll().run();
                } catch (BizException e) {
                    assertThat(e.code()).isIn("CHAT_CONFLICT", "CHAT_AGENT_FULL");
                }
                return null;
            });
            List<ChatMessageView> all =
                    buyers.messages(v.caller(), v.session(), 0, 100).items();
            assertThat(all)
                    .extracting(ChatMessageView::seq)
                    .isEqualTo(IntStream.rangeClosed(1, all.size()).boxed().toList());
            List<ChatSessionQueryApi.SessionEvent> changes = queries.events(v.session()).stream()
                    .filter(e -> e.type().equals("STATUS"))
                    .toList();
            for (int i = 1; i < changes.size(); i++) {
                assertThat(changes.get(i).from()).isEqualTo(changes.get(i - 1).to());
            }
            Map<String, Object> r = row(v);
            assertThat(r.get("status")).isEqualTo(changes.getLast().to().name());
            assertThat(r.get("agent_id") != null).isEqualTo("HUMAN_ACTIVE".equals(r.get("status")));
            assertThat(r.get("wait_deadline_at") != null).isEqualTo("WAITING_HUMAN".equals(r.get("status")));
            if ("HUMAN_ACTIVE".equals(r.get("status"))) {
                agents.end(v.session(), a.id());
            }
        }
    }

    /** 要求人工时发现接待的坐席已离线：换到队列，系统消息与序号一起落库。 */
    @Test
    void askingForAPersonSettlesAnAbsentAgentFirst() {
        Agent a = online();
        Visitor v = visitor();
        say(v, "hello");
        agents.accept(v.session(), a.id());
        say(v, "anyone?");
        back(v, "unanswered_since", 301);
        offline(a);
        online();
        assertThat(buyers.handoff(v.caller(), v.session()).status()).isEqualTo(ChatSessionStatus.WAITING_HUMAN);
        assertThat(transcript(v)).endsWith("AGENT_LEFT", "WAITING");
        assertThat(session(v).lastSeq()).isEqualTo(transcript(v).size());
        say(v, "still works");
    }

    @Test
    void anAbsentAgentGivesWayToAi() {
        Agent a = online();
        Visitor v = visitor();
        say(v, "hello");
        agents.accept(v.session(), a.id());
        agents.send(v.session(), a.id(), "reply-0001", "Hi, how can I help?");
        say(v, "price?");
        ai.on = true;
        offline(a);
        route.runOnce();
        assertThat(session(v).status()).as("还没到 5 分钟").isEqualTo(ChatSessionStatus.HUMAN_ACTIVE);
        back(v, "unanswered_since", 301);
        route.runOnce();
        assertThat(session(v).status()).isEqualTo(ChatSessionStatus.AI_ACTIVE);
        assertThat(transcript(v)).endsWith("AGENT_LEFT", "AI_TAKEOVER");
    }

    @Test
    void idleSessionsCloseAndCanBeContinuedForSevenDays() {
        Visitor v = visitor();
        say(v, "hello");
        back(v, "last_activity_at", 29 * 60);
        route.runOnce();
        assertThat(session(v).status()).isEqualTo(ChatSessionStatus.MESSAGE_ONLY);
        back(v, "last_activity_at", 61);
        route.runOnce();
        assertThat(session(v).status()).isEqualTo(ChatSessionStatus.CLOSED);
        assertThat(session(v).reopenUntil()).isNotNull();
        assertThat(published.of(ChatSessionClosed.class, v.session()))
                .singleElement()
                .satisfies(e -> assertThat(e.reason()).isEqualTo("IDLE"));
        assertThat(buyers.openSession(v.caller())).isEmpty();
        assertThat(buyers.current(v.caller()).orElseThrow().id()).isEqualTo(v.session());

        say(v, "back again");
        assertThat(session(v).status()).isEqualTo(ChatSessionStatus.MESSAGE_ONLY);
        assertThat(transcript(v)).contains("CLOSED", "REOPENED");

        buyers.close(v.caller(), v.session());
        buyers.close(v.caller(), v.session());
        failsWith(ChatError.CHAT_CONFLICT, () -> buyers.handoff(v.caller(), v.session()));
        back(v, "reopen_until", 8 * 86_400);
        failsWith(ChatError.CHAT_CONFLICT, () -> say(v, "too late"));
        assertThat(buyers.current(v.caller())).isEmpty();
        // 关不掉的消息没有留下
        assertThat(transcript(v)).endsWith("CLOSED");
    }

    // ---------------------------------------------------------------- 坐席

    @Test
    void onlyOneAgentGetsTheSessionAndOnlyTheyCanWrite() throws Exception {
        Agent a = online();
        Agent b = online();
        Visitor v = visitor();
        say(v, "hello");
        List<String> results = new ArrayList<>();
        for (Agent x : List.of(a, b)) {
            try {
                agents.accept(v.session(), x.id());
                results.add("ok");
            } catch (BizException e) {
                results.add(e.code());
            }
        }
        assertThat(results).containsExactly("ok", "CHAT_CONFLICT");
        assertThat(agents.accept(v.session(), a.id()).agentId()).isEqualTo(a.id());
        failsWith(ChatError.CHAT_CONFLICT, () -> agents.takeOver(v.session(), b.id()));
        failsWith(ChatError.CHAT_CONFLICT, () -> agents.send(v.session(), b.id(), "client-0001", "hi"));
        ChatMessageView sent = agents.send(v.session(), a.id(), "client-0001", "hi");
        assertThat(agents.send(v.session(), a.id(), "client-0001", "hi").seq()).isEqualTo(sent.seq());
        assertThat(sent.agentId()).isEqualTo(a.id());
        assertThat(buyers.messages(v.caller(), v.session(), sent.seq() - 1, 10).items())
                .singleElement()
                .satisfies(m -> {
                    assertThat(m.sender()).isEqualTo(ChatSender.AGENT);
                    assertThat(m.text()).isEqualTo("hi");
                    assertThat(m.agentId()).as("员工 id 不给买家").isNull();
                });

        // 转交：目标的问题用目标的文案
        Agent away = agent();
        failsWith(ChatError.CHAT_TARGET_OFFLINE, () -> agents.transfer(v.session(), a.id(), away.id()));
        failsWith(ChatError.CHAT_CONFLICT, () -> agents.transfer(v.session(), b.id(), a.id()));
        agents.transfer(v.session(), a.id(), b.id());
        failsWith(ChatError.CHAT_CONFLICT, () -> agents.send(v.session(), a.id(), "client-0002", "x"));
        assertThat(queries.served(v.session(), a.id())).as("已转走").isFalse();
        assertThat(queries.served(v.session(), b.id())).isTrue();
        assertThat(queries.served(v.session(), 999L)).isFalse();
        failsWith(ChatError.CHAT_CONFLICT, () -> agents.end(v.session(), a.id()));
        agents.end(v.session(), b.id());
        assertThat(session(v).status()).isEqualTo(ChatSessionStatus.CLOSED);
        assertThat(row(v).get("needs_followup")).isEqualTo(0);
    }

    @Test
    void concurrentAcceptsNeverExceedTheCapacityOfOneAgent() throws Exception {
        Agent a = online();
        List<Visitor> vs = IntStream.range(0, 8).mapToObj(i -> visitor()).toList();
        vs.forEach(v -> say(v, "hello"));
        ConcurrentHashMap<Long, String> outcome = new ConcurrentHashMap<>();
        var it = new java.util.concurrent.ConcurrentLinkedQueue<>(vs);
        parallel(8, () -> {
            Visitor v = it.poll();
            try {
                agents.accept(v.session(), a.id());
                outcome.put(v.session(), "ok");
            } catch (BizException e) {
                outcome.put(v.session(), e.code());
            }
            return null;
        });
        assertThat(outcome.values()).filteredOn("ok"::equals).hasSize(5);
        assertThat(outcome.values()).filteredOn("CHAT_AGENT_FULL"::equals).hasSize(3);
        assertThat(presence.presence(a.id()).serving()).isEqualTo(5);
        // 满了就不算有可接待的坐席
        Visitor next = visitor();
        say(next, "hello");
        assertThat(session(next).status()).isEqualTo(ChatSessionStatus.MESSAGE_ONLY);
        // 接管不限接待数
        assertThat(agents.takeOver(next.session(), a.id()).status()).isEqualTo(ChatSessionStatus.HUMAN_ACTIVE);
    }

    @Test
    void presenceFollowsTheManualStatusAndTheHeartbeat() {
        Agent a = agent();
        assertThat(presence.presence(a.id()).status()).isEqualTo(ChatPresenceStatus.OFFLINE);
        assertThat(presence.heartbeat(a.id()).status()).isEqualTo(ChatPresenceStatus.OFFLINE);
        Visitor v = visitor();
        say(v, "hello");
        failsWith(ChatError.CHAT_AGENT_OFFLINE, () -> agents.takeOver(v.session(), a.id()));
        presence.setStatus(a.id(), ChatPresenceStatus.AWAY);
        assertThat(presence.humanOnline()).isFalse();
        agents.takeOver(v.session(), a.id());

        presence.setStatus(a.id(), ChatPresenceStatus.ONLINE);
        assertThat(presence.humanOnline()).isTrue();
        offline(a);
        assertThat(presence.humanOnline()).isFalse();
        assertThat(presence.heartbeat(a.id()).status()).isEqualTo(ChatPresenceStatus.ONLINE);
        // 断开很久后再有心跳：要重新手动上线
        jdbc.sql("UPDATE chat_agent_presence SET heartbeat_at = heartbeat_at - INTERVAL 31 MINUTE WHERE agent_id = ?")
                .param(a.id())
                .update();
        assertThat(presence.heartbeat(a.id()).status()).isEqualTo(ChatPresenceStatus.OFFLINE);
        assertThat(presence.humanOnline()).isFalse();
    }

    @Test
    void businessHoursAreShownOnlyWhenConfigured() {
        assertThat(presence.businessHours()).isNull();
        int version = presence.settings().version();
        BusinessHoursSetting hours = new BusinessHoursSetting(
                "America/Los_Angeles", List.of(new DayHours("MON", "09:00", "18:00")), List.of());
        failsWith(
                CommonError.COMMON_INVALID_ARGUMENT,
                () -> presence.saveBusinessHours(new BusinessHoursSetting("x", hours.days(), List.of()), version, 1));
        int next = presence.saveBusinessHours(hours, version, 1);
        failsWith(ChatError.CHAT_CONFLICT, () -> presence.saveBusinessHours(hours, version, 1));
        assertThat(presence.businessHours().timezone()).isEqualTo("America/Los_Angeles");
        assertThat(presence.settings().hours()).isEqualTo(hours);
        presence.saveBusinessHours(null, next, 1);
        assertThat(presence.businessHours()).isNull();
    }

    // ---------------------------------------------------------------- 幂等、并发、校验

    @Test
    void theSameClientMessageIsStoredOnceEvenConcurrently() throws Exception {
        Visitor v = visitor();
        SendCommand cmd = new SendCommand("client-msg-1", "hello", null, null);
        List<Integer> seqs =
                parallel(6, () -> buyers.send(v.caller(), v.session(), cmd).seq());
        assertThat(seqs).containsOnly(1);
        assertThat(transcript(v)).filteredOn("BUYER"::equals).hasSize(1);
        // 大小写不同是另一条
        assertThat(buyers.send(v.caller(), v.session(), new SendCommand("CLIENT-MSG-1", "hello", null, null))
                        .seq())
                .isGreaterThan(1);
    }

    @Test
    void concurrentWritersProduceAContiguousSequence() throws Exception {
        Agent a = online();
        Visitor v = visitor();
        say(v, "hello");
        agents.accept(v.session(), a.id());
        parallel(8, () -> {
            for (int i = 0; i < 5; i++) {
                say(v, "buyer");
                agents.send(v.session(), a.id(), UUID.randomUUID().toString(), "agent");
            }
            return null;
        });
        List<Integer> seqs = buyers.messages(v.caller(), v.session(), 0, 100).items().stream()
                .map(ChatMessageView::seq)
                .toList();
        assertThat(seqs).isEqualTo(IntStream.rangeClosed(1, 83).boxed().toList());
        assertThat(session(v).lastSeq()).isEqualTo(83);
    }

    @Test
    void openingTwiceInOneBrowserGivesOneSession() throws Exception {
        Visitor v = visitor();
        buyers.close(v.caller(), v.session());
        List<Long> ids =
                parallel(5, () -> buyers.open(v.caller(), open("en")).session().id());
        assertThat(Set.copyOf(ids)).hasSize(1).doesNotContain(v.session());
    }

    @Test
    void invalidInputIsRefusedWithTheFieldName() {
        Visitor v = visitor();
        for (SendCommand bad : List.of(
                new SendCommand("short", "x", null, null),
                new SendCommand(null, "x", null, null),
                new SendCommand("client-id with space", "x", null, null),
                new SendCommand("client-0001", "  \u0000 ", null, null),
                new SendCommand("client-0001", "x".repeat(4001), null, null),
                new SendCommand("client-0001", null, null, null))) {
            failsWith(CommonError.COMMON_INVALID_ARGUMENT, () -> buyers.send(v.caller(), v.session(), bad));
        }
        failsWith(
                CommonError.COMMON_INVALID_ARGUMENT,
                () -> buyers.open(new ChatCaller(null, null), new OpenCommand("fr", null, null, null)));
        failsWith(
                CommonError.COMMON_INVALID_ARGUMENT,
                () -> buyers.open(
                        new ChatCaller(null, null),
                        new OpenCommand("en", null, null, java.util.Collections.nCopies(31, "a"))));
        assertThat(buyers.send(v.caller(), v.session(), new SendCommand("client-0001", "x".repeat(4000), null, null))
                        .seq())
                .isEqualTo(1);
        // 页面只留路径，上下文随消息更新
        assertThat(row(v).get("page")).isEqualTo("/products/enamel-pins");
        buyers.send(
                v.caller(),
                v.session(),
                new SendCommand("client-0002", "x", "/zh/products/tote?utm_source=mail#x", "tote-bag"));
        assertThat(row(v).get("page")).isEqualTo("/zh/products/tote");
        assertThat(row(v).get("listing_slug")).isEqualTo("tote-bag");
    }

    // ---------------------------------------------------------------- 归属

    @Test
    void nobodyElseCanReachASession() {
        Visitor mine = visitor();
        Visitor other = visitor();
        say(mine, "hello");
        for (ChatCaller c : List.of(
                other.caller(),
                new ChatCaller(null, null),
                new ChatCaller("x".repeat(43), null),
                new ChatCaller("", 7L),
                new ChatCaller(other.token(), 7L))) {
            failsWith(ChatError.CHAT_NOT_FOUND, () -> buyers.session(c, mine.session()));
            failsWith(ChatError.CHAT_NOT_FOUND, () -> buyers.messages(c, mine.session(), 0, 10));
            failsWith(ChatError.CHAT_NOT_FOUND, () -> buyers.send(c, mine.session(), msg("x")));
            failsWith(ChatError.CHAT_NOT_FOUND, () -> buyers.handoff(c, mine.session()));
            failsWith(ChatError.CHAT_NOT_FOUND, () -> buyers.close(c, mine.session()));
            failsWith(ChatError.CHAT_NOT_FOUND, () -> buyers.stream(c, mine.session(), 0, null, null));
        }
        failsWith(ChatError.CHAT_NOT_FOUND, () -> buyers.session(mine.caller(), 1L));
        // 过期的访客凭证
        jdbc.sql("UPDATE chat_visitor SET expires_at = UTC_TIMESTAMP(3) - INTERVAL 1 SECOND WHERE id ="
                        + " (SELECT visitor_id FROM chat_session WHERE id = ?)")
                .param(mine.session())
                .update();
        failsWith(ChatError.CHAT_NOT_FOUND, () -> session(mine));
    }

    @Test
    void signingInBindsTheBrowsersSessionsAndReplacesTheCredential() {
        long contact = System.nanoTime();
        long stranger = contact + 1;
        Visitor v = visitor();
        say(v, "hello");
        Visitor in = signIn(v, contact);
        assertThat(row(v).get("contact_id")).isEqualTo(contact);
        assertThat(session(in).id()).isEqualTo(v.session());
        assertThat(buyers.identify(in.caller()).newVisitorToken()).as("只换发一次").isNull();

        // 旧凭证作废：匿名 404
        failsWith(ChatError.CHAT_NOT_FOUND, () -> session(v));
        assertThat(buyers.current(v.caller())).isEmpty();
        // 换一台设备、没有凭证也能看到
        ChatCaller otherDevice = new ChatCaller(null, contact);
        assertThat(buyers.openSession(otherDevice).orElseThrow().id()).isEqualTo(v.session());
        assertThat(buyers.session(otherDevice, v.session()).id()).isEqualTo(v.session());
        assertThat(buyers.open(otherDevice, open("en")).created()).isFalse();

        // 登出后带着新凭证：等于没有凭证
        Visitor out = signOut(in);
        assertThat(buyers.current(out.caller())).isEmpty();
        assertThat(buyers.openSession(out.caller())).isEmpty();
        failsWith(ChatError.CHAT_NOT_FOUND, () -> session(out));
        failsWith(ChatError.CHAT_NOT_FOUND, () -> say(out, "x"));
        // 登出后的匿名新会话不归前一人，也看不到前一人的
        Opened fresh = buyers.open(out.caller(), open("en"));
        assertThat(fresh.created()).isTrue();
        assertThat(fresh.newVisitorToken()).isNotNull().isNotEqualTo(in.token());
        Visitor anonymous = new Visitor(fresh.newVisitorToken(), fresh.session().id(), null);
        say(anonymous, "someone else");
        assertThat(row(anonymous).get("contact_id")).isNull();
        failsWith(ChatError.CHAT_NOT_FOUND, () -> buyers.session(otherDevice, anonymous.session()));

        // 同一浏览器换人登录：前一人的看不到，也不会改绑
        Visitor other = new Visitor(in.token(), v.session(), stranger);
        assertThat(buyers.identify(other.caller()).newVisitorToken()).isNull();
        assertThat(buyers.current(other.caller())).isEmpty();
        failsWith(ChatError.CHAT_NOT_FOUND, () -> session(other));
        Opened theirs = buyers.open(other.caller(), open("en"));
        assertThat(theirs.created()).isTrue();
        assertThat(theirs.newVisitorToken()).isNotNull();
        assertThat(row(v).get("contact_id")).isEqualTo(contact);
    }

    /** 已登录而没有访客凭证（换设备、清了 Cookie）同时打开：只建一条。 */
    @Test
    void oneContactOpeningOnSeveralDevicesAtOnceGetsOneSession() throws Exception {
        for (int round = 0; round < 5; round++) {
            ChatCaller c = new ChatCaller(null, System.nanoTime());
            List<Long> ids =
                    parallel(6, () -> buyers.open(c, open("en")).session().id());
            assertThat(Set.copyOf(ids)).hasSize(1);
        }
    }

    /** 写消息、查当前会话、建会话都不算在线；读消息才算。 */
    @Test
    void onlyStreamsAndReadingMessagesCountAsOnline() {
        Visitor v = visitor();
        say(v, "hello");
        buyers.current(v.caller());
        session(v);
        assertThat(row(v).get("buyer_seen_at")).isNull();
        assertThat(queries.find(v.session()).orElseThrow().buyerOnline()).isFalse();
        buyers.messages(v.caller(), v.session(), 1, 10);
        assertThat(row(v).get("buyer_seen_seq")).isEqualTo(1);
        assertThat(queries.find(v.session()).orElseThrow().buyerOnline()).isTrue();
    }

    @Test
    void forgettingTheBrowserRevokesTheCredentialAndKeepsTheSessionForStaff() {
        Visitor v = visitor();
        say(v, "hello");
        buyers.forget(v.token());
        buyers.forget(v.token());
        buyers.forget(null);
        failsWith(ChatError.CHAT_NOT_FOUND, () -> session(v));
        assertThat(queries.messages(v.session(), 0, 10)).isNotEmpty();
        // 已登录：凭证作废，登录仍能看自己的会话
        long contact = System.nanoTime();
        Visitor in = signIn(visitor(), contact);
        buyers.forget(in.token());
        assertThat(session(in).id()).isEqualTo(in.session());
        assertThat(buyers.open(in.caller(), open("en")).created()).isFalse();
    }

    /** 会话里由别的联系人提交过询盘：登录绑定时跳过；本人提交的照绑；不止一人的也跳过。 */
    @Test
    void bindingSkipsSessionsLinkedToSomeoneElse() {
        long me = System.nanoTime();
        Visitor mine = visitor();
        buyers.inquirySubmitted(mine.session(), me, "OPM");
        signIn(mine, me);
        assertThat(row(mine).get("contact_id")).isEqualTo(me);
        Visitor theirs = visitor();
        buyers.inquirySubmitted(theirs.session(), me + 1, "OPT");
        signIn(theirs, me + 2);
        assertThat(row(theirs).get("contact_id")).isNull();
        Visitor both = visitor();
        buyers.inquirySubmitted(both.session(), me + 3, "OPB");
        buyers.inquirySubmitted(both.session(), me + 4, "OPB");
        assertThat(row(both).get("linked_contact_id")).isEqualTo(0L);
        signIn(both, me + 3);
        assertThat(row(both).get("contact_id")).isNull();
    }

    /** 事件补挂只在空时写：不回退到旧商机，处理过的待跟进不再冒出来；直接挂接可以换到新商机。 */
    @Test
    void theEventOnlyFillsAnEmptyOpportunity() {
        Agent a = agent();
        Visitor v = visitor();
        say(v, "hello");
        buyers.inquirySubmitted(v.session(), 7L, "OPE1");
        assertThat(row(v).get("opportunity_no")).isEqualTo("OPE1");
        agents.clearFollowup(v.session(), a.id());
        buyers.inquirySubmitted(v.session(), 7L, "OPE1");
        buyers.attachOpportunityIfAbsent(v.session(), "OPE1");
        assertThat(row(v).get("needs_followup")).isEqualTo(0);
        buyers.attachOpportunity(v.session(), "OPE2");
        assertThat(row(v).get("opportunity_no")).isEqualTo("OPE2");
        assertThat(row(v).get("needs_followup")).isEqualTo(1);
        buyers.inquirySubmitted(v.session(), 7L, "OPE1");
        buyers.attachOpportunityIfAbsent(v.session(), "OPE1");
        assertThat(row(v).get("opportunity_no")).isEqualTo("OPE2");
    }

    /** 绑定与写消息、路由、关闭同时发生：不死锁；绑定后匿名写一律 404。 */
    @Test
    void bindingWhileWritingNeverDeadlocks() throws Exception {
        for (int round = 0; round < 15; round++) {
            Visitor v = visitor();
            say(v, "hello");
            long contact = System.nanoTime();
            var work = new java.util.concurrent.ConcurrentLinkedQueue<Runnable>(List.of(
                    () -> buyers.identify(v.as(contact)),
                    () -> say(v, "a"),
                    () -> say(v, "b"),
                    () -> buyers.messages(v.caller(), v.session(), 0, 10),
                    () -> buyers.close(v.caller(), v.session()),
                    () -> buyers.open(v.caller(), open("en"))));
            parallel(6, () -> {
                try {
                    work.poll().run();
                } catch (BizException e) {
                    assertThat(e.code()).isEqualTo("CHAT_NOT_FOUND");
                }
                return null;
            });
            assertThat(row(v).get("contact_id")).isEqualTo(contact);
        }
    }

    @Test
    void neverChattedContactsLeaveNoLockRow() {
        long contact = System.nanoTime();
        assertThat(privacyApi.anonymizeContact(contact)).isZero();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM chat_contact_lock WHERE contact_id = ?")
                        .param(contact)
                        .query(Long.class)
                        .single())
                .isZero();
    }

    /** 已失效（匿名化）的联系人：不再绑定、不再建会话。 */
    @Test
    void anInvalidContactCannotBindOrOpen() {
        Visitor v = visitor();
        long contact = System.nanoTime();
        contacts.gone.add(contact);
        assertThat(buyers.identify(v.as(contact)).newVisitorToken()).isNull();
        assertThat(row(v).get("contact_id")).isNull();
        failsWith(ChatError.CHAT_NOT_FOUND, () -> buyers.open(new ChatCaller(null, contact), open("en")));
    }

    /** 匿名化与建会话、绑定同时发生：最后没有留下绑定着它的会话。 */
    @Test
    void openingWhileTheContactIsBeingAnonymizedLeavesNothingBehind() throws Exception {
        for (int round = 0; round < 10; round++) {
            long contact = System.nanoTime();
            Visitor v = visitor();
            var work = new java.util.concurrent.ConcurrentLinkedQueue<Runnable>(List.of(
                    () -> buyers.open(new ChatCaller(null, contact), open("en")),
                    () -> buyers.identify(v.as(contact)),
                    () -> {
                        contacts.gone.add(contact);
                        privacyApi.anonymizeContact(contact);
                    }));
            parallel(3, () -> {
                try {
                    work.poll().run();
                } catch (BizException e) {
                    assertThat(e.code()).isEqualTo("CHAT_NOT_FOUND");
                }
                return null;
            });
            assertThat(jdbc.sql("SELECT COUNT(*) FROM chat_session WHERE contact_id = ?")
                            .param(contact)
                            .query(Long.class)
                            .single())
                    .isZero();
            assertThat(jdbc.sql("SELECT COUNT(*) FROM chat_visitor WHERE contact_id = ?")
                            .param(contact)
                            .query(Long.class)
                            .single())
                    .isZero();
        }
    }

    /** 往来事件：有联系人或商机的会话每日一次；匿名会话没有。 */
    @Test
    void activityIsPublishedOncePerDayForKnownBuyersOnly() {
        Visitor anonymous = visitor();
        say(anonymous, "a");
        assertThat(published.of(ChatActivity.class, anonymous.session())).isEmpty();
        long contact = System.nanoTime();
        Visitor v = signIn(visitor(), contact);
        say(v, "a");
        say(v, "b");
        assertThat(published.of(ChatActivity.class, v.session()))
                .singleElement()
                .satisfies(e -> {
                    assertThat(e.contactId()).isEqualTo(contact);
                    assertThat(e.opportunityNo()).isNull();
                });
        jdbc.sql("UPDATE chat_session SET activity_on = activity_on - INTERVAL 1 DAY WHERE id = ?")
                .param(v.session())
                .update();
        say(v, "c");
        assertThat(published.of(ChatActivity.class, v.session())).hasSize(2);
    }

    /** 并发首个登录请求：只换发一次。 */
    @Test
    void concurrentFirstRequestsAfterSigningInReplaceTheCredentialOnce() throws Exception {
        Visitor v = visitor();
        long contact = System.nanoTime();
        List<String> tokens =
                parallel(6, () -> String.valueOf(buyers.identify(v.as(contact)).newVisitorToken()));
        assertThat(tokens).filteredOn(t -> !"null".equals(t)).hasSize(1);
        assertThat(buyers.session(v.as(contact), v.session()).id()).isEqualTo(v.session());
    }

    // ---------------------------------------------------------------- 密文

    @Test
    void textIsEncryptedAndOnlyTheMaskedCopyIsSearchable() {
        Visitor v = visitor();
        String secret = "Please write to jane.buyer@acme-example.com or call (415) 555-0123 about SECRETWORD";
        say(v, secret);
        byte[] stored = jdbc.sql("SELECT text_cipher FROM chat_message WHERE session_id = ? AND seq = 1")
                .param(v.session())
                .query(byte[].class)
                .single();
        assertThat(new String(stored, StandardCharsets.ISO_8859_1)).doesNotContain("SECRETWORD");
        assertThat(new String(cipher.decrypt(stored), StandardCharsets.UTF_8)).isEqualTo(secret);
        String masked = jdbc.sql("SELECT masked_text FROM chat_message WHERE session_id = ? AND seq = 1")
                .param(v.session())
                .query(String.class)
                .single();
        assertThat(masked).doesNotContain("jane.buyer").doesNotContain("555-0123");
        String token = jdbc.sql("SELECT token_hash FROM chat_visitor WHERE id = (SELECT visitor_id FROM chat_session"
                        + " WHERE id = ?)")
                .param(v.session())
                .query(String.class)
                .single();
        assertThat(token).hasSize(64).doesNotContain(v.token());

        SessionFilter filter = new SessionFilter(null, null, null, "SECRETWORD");
        assertThat(queries.search(filter, new PageQuery(1, 10)).items())
                .extracting(ChatAgentSessionView::id)
                .containsExactly(v.session());
        assertThat(queries.search(new SessionFilter(null, null, null, "jane.buyer@"), new PageQuery(1, 10))
                        .items())
                .isEmpty();
        assertThat(queries.messages(v.session(), 0, 10).getFirst().text()).isEqualTo(secret);
        assertThat(queries.messages(v.session(), 0, 10).getFirst().toString()).doesNotContain("SECRETWORD");
    }

    @Test
    void systemMessagesFollowTheSessionLanguage() {
        Opened o = buyers.open(new ChatCaller(null, null), open("zh"));
        Visitor v = new Visitor(o.newVisitorToken(), o.session().id(), null);
        say(v, "你好");
        ChatMessageView zh =
                buyers.messages(v.caller(), v.session(), 1, 1).items().getFirst();
        assertThat(zh.systemCode()).isEqualTo(ChatSystemCode.NO_AGENT);
        assertThat(zh.text()).contains("留言").doesNotContain("分钟");
        Visitor en = visitor();
        say(en, "hi");
        assertThat(buyers.messages(en.caller(), en.session(), 1, 1)
                        .items()
                        .getFirst()
                        .text())
                .startsWith("Our team is not online");
        assertThat(queries.messages(en.session(), 1, 1).getFirst().text()).contains("留言");
    }

    // ---------------------------------------------------------------- 联系方式与待跟进

    @Test
    void submittingContactDetailsHidesTheCardAndCreatesAFollowUp() {
        Visitor v = visitor();
        say(v, "hello");
        long before = todos.countTodo(null, null, List.of()).getOrDefault("CHAT_PENDING", 0L);
        buyers.attachOpportunity(v.session(), "OP123");
        buyers.attachOpportunity(v.session(), "OP123");
        assertThat(session(v).contactSubmitted()).isTrue();
        assertThat(session(v).showContactCard()).isFalse();
        assertThat(row(v).get("followup_reason")).isEqualTo("CONTACT_SUBMITTED");
        assertThat(queries.byOpportunity("OP123"))
                .extracting(ChatAgentSessionView::id)
                .contains(v.session());
        assertThat(queries.events(v.session()).stream().filter(e -> e.type().equals("CONTACT")))
                .hasSize(1);
        // 之后的留言不盖掉原因，卡片不再弹
        for (int i = 0; i < 6; i++) {
            say(v, "more");
        }
        assertThat(row(v).get("followup_reason")).isEqualTo("CONTACT_SUBMITTED");
        assertThat(session(v).showContactCard()).isFalse();
        assertThat(before).isGreaterThanOrEqualTo(1);

        Agent a = agent();
        agents.clearFollowup(v.session(), a.id());
        agents.clearFollowup(v.session(), a.id());
        assertThat(row(v).get("needs_followup")).isEqualTo(0);
        assertThat(todos.countTodo(null, null, List.of("CHAT_PENDING")).get("CHAT_PENDING"))
                .isEqualTo(before - 1);
        assertThat(queries.desk(DeskQueue.FOLLOWUP, a.id(), new PageQuery(1, 100))
                        .items())
                .noneMatch(s -> s.id() == v.session());
    }

    // ---------------------------------------------------------------- 邮件

    List<JsonNode> mailsTo(String address) throws Exception {
        String q = URLEncoder.encode("to:\"" + address + "\"", StandardCharsets.UTF_8);
        HttpResponse<String> r = http.send(
                HttpRequest.newBuilder(URI.create("http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025)
                                + "/api/v1/search?limit=200&query=" + q))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        List<JsonNode> out = new ArrayList<>();
        json.readTree(r.body()).get("messages").forEach(out::add);
        return out;
    }

    @Test
    void waitingMessagesAreMailedToStaffAtMostOncePerTenMinutes() throws Exception {
        Agent a = agent();
        Visitor v = visitor();
        say(v, "call me at jane@acme-example.com SECRETWORD");
        mails.sendPending();
        assertThat(mailsTo(a.email())).hasSize(1);
        JsonNode m = mailsTo(a.email()).getFirst();
        assertThat(m.get("Subject").asString()).contains(ChatNumbers.sessionNo(v.session()));
        assertThat(m.get("Snippet").asString()).doesNotContain("SECRETWORD").doesNotContain("jane@");
        say(v, "more");
        say(v, "and more");
        mails.sendPending();
        assertThat(mailsTo(a.email())).hasSize(1);
        back(v, "followup_mailed_at", 601);
        mails.sendPending();
        assertThat(mailsTo(a.email())).hasSize(2);
        back(v, "followup_mailed_at", 601);
        mails.sendPending();
        assertThat(mailsTo(a.email())).as("没有新留言不再发").hasSize(2);
        // 处理掉之后不发
        say(v, "once more");
        agents.clearFollowup(v.session(), a.id());
        mails.sendPending();
        assertThat(mailsTo(a.email())).hasSize(2);
    }

    @Test
    void withNobodyToNotifyTheMailWaitsInsteadOfBeingDropped() throws Exception {
        Visitor v = visitor();
        say(v, "hello");
        mails.sendPending();
        assertThat(row(v).get("followup_mail_due")).isNotNull();
        assertThat(row(v).get("followup_mailed_at")).isNull();
        Agent a = agent();
        mails.sendPending();
        assertThat(mailsTo(a.email())).hasSize(1);
    }

    @Test
    void aReplyToABuyerWhoLeftIsMailedOnceToAVerifiedContact() throws Exception {
        Agent a = online();
        long contact = System.nanoTime();
        String email = "buyer." + contact + "@acme-example.com";
        contacts.addresses.put(contact, new ChatContactDirectory.ContactAddress(email, "zh-CN", "Jane", true));
        Visitor v = signIn(visitor(), contact);
        say(v, "hello");
        agents.accept(v.session(), a.id());
        agents.send(v.session(), a.id(), "reply-0001", "SECRETWORD answer");
        // 在线只认连接与 GET messages：读一次消息算在线
        buyers.messages(v.caller(), v.session(), 1, 10);
        mails.sendOffline();
        assertThat(mailsTo(email)).as("买家刚刚还在").isEmpty();
        back(v, "buyer_seen_at", 301);
        // 收起面板时查当前会话不算在线、不算已读
        for (int i = 0; i < 3; i++) {
            buyers.current(v.caller());
        }
        mails.sendOffline();
        mails.sendOffline();
        assertThat(mailsTo(email)).hasSize(1);
        JsonNode m = mailsTo(email).getFirst();
        assertThat(m.get("From").get("Address").asString()).endsWith("@voyageseekllc.com");
        assertThat(m.get("ReplyTo").get(0).get("Address").asString()).isEqualTo("partners@voyageseekllc.com");
        assertThat(m.get("Subject").asString()).contains("回复了您的咨询");
        assertThat(m.get("Snippet").asString()).doesNotContain("SECRETWORD");

        // 30 分钟内再回复不再发；过了间隔才发
        agents.send(v.session(), a.id(), "reply-0002", "again");
        mails.sendOffline();
        assertThat(mailsTo(email)).hasSize(1);
        back(v, "offline_mailed_at", 1801);
        mails.sendOffline();
        assertThat(mailsTo(email)).hasSize(2);

        // 买家回来看过了就不发
        agents.send(v.session(), a.id(), "reply-0003", "third");
        int seq = session(v).lastSeq();
        buyers.messages(v.caller(), v.session(), seq, 10);
        back(v, "buyer_seen_at", 301);
        back(v, "offline_mailed_at", 1801);
        mails.sendOffline();
        assertThat(mailsTo(email)).hasSize(2);
    }

    @Test
    void anUnverifiedOrAnonymousBuyerIsNeverMailed() throws Exception {
        Agent a = online();
        long contact = System.nanoTime();
        String email = "buyer." + contact + "@acme-example.com";
        contacts.addresses.put(contact, new ChatContactDirectory.ContactAddress(email, "en-US", "Jane", false));
        Visitor v = signIn(visitor(), contact);
        say(v, "hello");
        agents.accept(v.session(), a.id());
        buyers.messages(v.caller(), v.session(), 1, 10);
        agents.send(v.session(), a.id(), "reply-0001", "answer");
        back(v, "buyer_seen_at", 301);
        mails.sendOffline();
        assertThat(mailsTo(email)).isEmpty();
        assertThat(row(v).get("offline_mail_seq")).as("不再每轮重查").isNotEqualTo(0);
    }

    // ---------------------------------------------------------------- 匿名化与留存

    long count(String table, long sessionId) {
        return jdbc.sql("SELECT COUNT(*) FROM " + table + " WHERE session_id = ?")
                .param(sessionId)
                .query(Long.class)
                .single();
    }

    @Test
    void anonymizingAContactClearsTheirConversationsAndCredentials() {
        long contact = System.nanoTime();
        Visitor v = signIn(visitor(), contact);
        say(v, "my secret SECRETWORD");
        jdbc.sql("INSERT INTO chat_summary (id, session_id, version_no, upto_seq, content_cipher, created_at)"
                        + " VALUES (?, ?, 1, 1, ?, UTC_TIMESTAMP(3))")
                .params(System.nanoTime(), v.session(), cipher.encrypt("{}".getBytes(StandardCharsets.UTF_8)))
                .update();
        // 关掉后又开了一条
        buyers.close(v.caller(), v.session());
        Visitor second = new Visitor(
                v.token(), buyers.open(v.caller(), open("en")).session().id(), contact);
        say(second, "second");
        Visitor bystander = visitor();
        say(bystander, "other");

        assertThat(privacyApi.anonymizeContact(contact)).isEqualTo(2);
        assertThat(privacyApi.anonymizeContact(contact)).isZero();
        for (Visitor x : List.of(v, second)) {
            Map<String, Object> r = row(x);
            assertThat(r.get("status")).isEqualTo("CLOSED");
            for (String c : List.of("contact_id", "visitor_id", "page", "listing_slug", "list_slugs", "agent_name")) {
                assertThat(r.get(c)).as(c).isNull();
            }
            assertThat(jdbc.sql("SELECT COUNT(*) FROM chat_message WHERE session_id = ? AND (text_cipher IS NOT NULL"
                                    + " OR masked_text IS NOT NULL OR client_message_id IS NOT NULL)")
                            .param(x.session())
                            .query(Long.class)
                            .single())
                    .isZero();
            assertThat(count("chat_message", x.session())).as("条数保留作统计").isPositive();
            failsWith(ChatError.CHAT_NOT_FOUND, () -> session(x));
            failsWith(ChatError.CHAT_NOT_FOUND, () -> buyers.session(new ChatCaller(null, contact), x.session()));
            failsWith(ChatError.CHAT_NOT_FOUND, () -> agents.takeOver(x.session(), 1L));
        }
        assertThat(queries.latestSummary(v.session())).isEmpty();
        assertThat(queries.messages(v.session(), 0, 10).getFirst().text()).isEmpty();
        assertThat(session(bystander).status()).isEqualTo(ChatSessionStatus.MESSAGE_ONLY);
        // 没有登录、只提交过联系方式的会话按会话号处理
        buyers.attachOpportunity(bystander.session(), "OP9");
        assertThat(privacyApi.anonymizeSession(bystander.session())).isTrue();
        assertThat(privacyApi.anonymizeSession(bystander.session())).isFalse();
        assertThat(row(bystander).get("opportunity_no")).isEqualTo("OP9");
    }

    @Test
    void retentionDeletesAnonymousSessionsAfter90DaysAndLeavesOpportunitiesToB2b() {
        ChatRetentionJob job = new ChatRetentionJob(privacy, settings, time, null);
        Visitor young = visitor();
        Visitor old = visitor();
        Visitor withOpportunity = visitor();
        Visitor ancient = visitor();
        for (Visitor v : List.of(young, old, withOpportunity, ancient)) {
            say(v, "text");
        }
        buyers.attachOpportunity(withOpportunity.session(), "OPR1");
        buyers.attachOpportunity(ancient.session(), "OPR2");
        back(young, "last_activity_at", 89L * 86_400);
        back(old, "last_activity_at", 91L * 86_400);
        back(withOpportunity, "last_activity_at", 91L * 86_400);
        back(ancient, "last_activity_at", 735L * 86_400);
        jdbc.sql("UPDATE chat_visitor SET expires_at = UTC_TIMESTAMP(3) - INTERVAL 1 DAY WHERE id ="
                        + " (SELECT visitor_id FROM chat_session WHERE id = ?)")
                .param(old.session())
                .update();
        // 匿名化后没有联系人与商机，不能被当成匿名会话删掉：留作统计
        long contact = System.nanoTime();
        Visitor signedIn = signIn(visitor(), contact);
        say(signedIn, "text");
        back(signedIn, "last_activity_at", 735L * 86_400);
        Visitor erased = signIn(visitor(), contact + 1);
        say(erased, "text");
        privacyApi.anonymizeContact(contact + 1);
        back(erased, "last_activity_at", 91L * 86_400);
        long visitors =
                jdbc.sql("SELECT COUNT(*) FROM chat_visitor").query(Long.class).single();

        job.purge();
        job.purge();

        assertThat(count("chat_message", young.session())).isPositive();
        for (String t : List.of("chat_message", "chat_event")) {
            assertThat(count(t, old.session())).as(t).isZero();
        }
        assertThat(jdbc.sql("SELECT COUNT(*) FROM chat_session WHERE id = ?")
                        .param(old.session())
                        .query(Long.class)
                        .single())
                .isZero();
        assertThat(row(withOpportunity).get("anonymized_at")).isNull();
        // 有商机的随商机，由 b2b 调匿名化接口
        assertThat(row(ancient).get("anonymized_at")).isNull();
        for (Visitor v : List.of(signedIn, erased)) {
            assertThat(row(v).get("anonymized_at")).isNotNull();
            assertThat(row(v).get("contact_id")).isNull();
            assertThat(count("chat_message", v.session())).isPositive();
            assertThat(count("chat_event", v.session())).isPositive();
        }
        assertThat(jdbc.sql("SELECT COUNT(*) FROM chat_visitor")
                        .query(Long.class)
                        .single())
                .isLessThan(visitors);
    }

    /** 每次状态变化都留痕：前后状态、原因、操作者。 */
    @Test
    void everyStatusChangeIsRecorded() {
        Agent a = online();
        Visitor v = visitor();
        say(v, "hello");
        agents.accept(v.session(), a.id());
        agents.end(v.session(), a.id());
        assertThat(queries.events(v.session()).stream()
                        .filter(e -> e.type().equals("STATUS"))
                        .map(e -> e.from() + ">" + e.to() + ":" + e.reason() + ":" + e.actor() + ":" + e.actorId()))
                .containsExactly(
                        "NEW>WAITING_HUMAN:BUYER_MESSAGE:BUYER:null",
                        "WAITING_HUMAN>HUMAN_ACTIVE:AGENT_ACCEPT:AGENT:" + a.id(),
                        "HUMAN_ACTIVE>CLOSED:AGENT_END:AGENT:" + a.id());
    }
}
