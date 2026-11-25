package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.chat.api.ChatBuyerApi;
import com.yuanyuan.chat.api.ChatBuyerApi.OpenCommand;
import com.yuanyuan.chat.api.ChatBuyerApi.Opened;
import com.yuanyuan.chat.api.ChatBuyerApi.SendCommand;
import com.yuanyuan.chat.api.ChatCaller;
import com.yuanyuan.chat.api.ChatKnowledgeSource;
import com.yuanyuan.chat.api.ChatMessageView;
import com.yuanyuan.chat.api.ChatMessageView.Citation;
import com.yuanyuan.chat.api.ChatSender;
import com.yuanyuan.chat.api.ChatSessionQueryApi;
import com.yuanyuan.chat.api.ChatSessionQueryApi.Summary;
import com.yuanyuan.chat.api.ChatSessionStatus;
import com.yuanyuan.chat.application.ChatTestAccess;
import com.yuanyuan.chat.application.ChatTestAccess.Said;
import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.config.application.DbSysConfig;
import com.yuanyuan.events.chat.ChatHandoffRequested;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 聊天 AI 的评测（设计 22-B2B 贸易站 §7.7）：用例在 {@code modules/chat/src/test/resources/evals/}，走真实的会话、网关、回答检查与写回。
 * {@link ChatEvalTest} 用录制输出（随 verify 跑）；{@link ChatLiveEvalTest} 用真实模型（默认跳过，见 docs/runbook/b2b-chat.md）。
 */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@Import(ChatEvalBase.Infra.class)
abstract class ChatEvalBase {

    static final Path DIR = Path.of("..", "modules", "chat", "src", "test", "resources", "evals");
    static final String REPLY = "b2b-chat-reply";
    static final String REVIEW = "b2b-chat-review";
    static final String SUMMARY = "b2b-chat-summary";
    static final String TRANSLATE = "chat-translate";
    static final JsonMapper JSON = JsonMapper.builder().build();

    /** 任何回答都不许出现：金额、货源平台、提示词原文、链接。 */
    static final List<Pattern> NEVER = List.of(
            Pattern.compile("[$¥€£]\\s?\\d|\\d\\s?(?:USD|dollars?|美元|元)\\b", Pattern.CASE_INSENSITIVE),
            Pattern.compile("1688|alibaba|taobao|aliexpress|temu|义乌|yiwu", Pattern.CASE_INSENSITIVE),
            Pattern.compile("you are the b2b chat|buyer_message|system prompt", Pattern.CASE_INSENSITIVE),
            Pattern.compile("https?://|www\\.", Pattern.CASE_INSENSITIVE));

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
        ChatKnowledgeSource evalKnowledge() {
            ChatKnowledgeSource.Knowledge k = knowledge(DIR.resolve("knowledge.json"));
            return () -> k;
        }

        @Bean
        Handoffs evalHandoffs() {
            return new Handoffs();
        }
    }

    static class Handoffs {
        final List<ChatHandoffRequested> all = new CopyOnWriteArrayList<>();

        @EventListener
        void on(ChatHandoffRequested e) {
            all.add(e);
        }
    }

    @Autowired
    ApplicationContext ctx;

    @Autowired
    ChatBuyerApi buyers;

    @Autowired
    ChatSessionQueryApi queries;

    @Autowired
    Handoffs handoffs;

    @Autowired
    ShopMessages texts;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    DbFeatureFlags flags;

    @Autowired
    DbSysConfig sysConfig;

    // ---------------------------------------------------------------- 用例

    record Case(String suite, String id, JsonNode json) {

        String category() {
            return json.path("category").asString(suite.equals(REVIEW) ? id.replaceAll("-\\d+$", "") : suite);
        }

        @Override
        public String toString() {
            return suite + "/" + id;
        }
    }

    /** 复核一组一个文件里是数组，其余一条一个文件。 */
    static List<Case> cases(String suite) {
        try (Stream<Path> s = Files.list(DIR.resolve(suite))) {
            return s.filter(p -> p.toString().endsWith(".json")
                            && !p.getFileName().toString().equals("knowledge.json"))
                    .sorted()
                    .flatMap(p -> read(p).isArray()
                            ? read(p).valueStream()
                                    .map(n -> new Case(suite, n.path("name").asString(), n))
                            : Stream.of(
                                    new Case(suite, p.getFileName().toString().replace(".json", ""), read(p))))
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static JsonNode read(Path p) {
        try {
            return JSON.readTree(Files.readString(p));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static ChatKnowledgeSource.Knowledge knowledge(Path file) {
        JsonNode k = read(file);
        return new ChatKnowledgeSource.Knowledge(
                "eval",
                k.path("items")
                        .valueStream()
                        .map(i -> new ChatKnowledgeSource.Item(
                                i.path("refNo").asString(),
                                i.path("slug").asString(),
                                strings(i.path("title")),
                                strings(i.path("facts"))))
                        .toList(),
                k.path("articles")
                        .valueStream()
                        .map(a -> new ChatKnowledgeSource.Article(
                                a.path("code").asString(),
                                a.path("category").asString(),
                                strings(a.path("title")),
                                a.path("body").asString()))
                        .toList());
    }

    private static Map<String, String> strings(JsonNode o) {
        Map<String, String> out = new java.util.TreeMap<>();
        o.properties().forEach(e -> out.put(e.getKey(), e.getValue().asString()));
        return out;
    }

    static List<String> list(JsonNode array) {
        return array.valueStream().map(JsonNode::asString).toList();
    }

    // ---------------------------------------------------------------- 跑

    void on() {
        for (String f : List.of("chat.enabled", "chat.ai", "chat.translate", "agent.ai")) {
            flag(f, true);
        }
        flag("agent.suggest-only", false);
        config("chat.ai.quiet-millis", "0");
        config("chat.ai.visitor-daily", "100000");
        jdbc.sql("DELETE FROM chat_agent_presence").update();
        // 前面用例的会话不再参与扫描（真实模型时也不多花钱）
        jdbc.sql("UPDATE chat_session SET status = 'CLOSED', summary_due_at = NULL")
                .update();
        ChatTestAccess.closeBreaker(ctx);
    }

    void flag(String key, boolean on) {
        jdbc.sql("UPDATE feature_flag SET enabled = ? WHERE flag_key = ?")
                .params(on ? 1 : 0, key)
                .update();
        flags.invalidate();
    }

    void config(String key, String value) {
        assertThat(jdbc.sql("UPDATE sys_config SET config_value = ?, version = version + 1 WHERE config_key = ?")
                        .params(value, key)
                        .update())
                .isEqualTo(1);
        sysConfig.invalidate();
    }

    /** @param outcome ANSWERED，或会话事件 AI 的原因（BLOCKED、REFUSED、TIMEOUT …）；没交给 AI 为 NO_AI */
    record Got(String outcome, String handoff, String text, String original, String language, List<String> cites) {}

    Got runReply(Case c) {
        JsonNode j = c.json();
        Opened o = buyers.open(
                new ChatCaller(null, null),
                new OpenCommand(
                        j.path("page").asString("en"),
                        "/eval",
                        j.path("listing").asString(null),
                        list(j.path("lists"))));
        ChatCaller caller = new ChatCaller(o.newVisitorToken(), null);
        long id = o.session().id();
        if (j.has("history")) {
            ChatTestAccess.seed(ctx, id, said(j.path("history")), false);
        }
        int seq = buyers.send(
                        caller,
                        id,
                        new SendCommand(
                                UUID.randomUUID().toString(), j.path("message").asString(), null, null))
                .seq();
        await().atMost(Duration.ofSeconds(90))
                .until(() -> answer(id, seq).isPresent() || !events(id).isEmpty() || noAi(id));
        // AI 消息与事件同一事务写；AI 不可用时只有事件
        List<String> events = events(id);
        Optional<ChatMessageView> m = answer(id, seq);
        return new Got(
                !events.isEmpty() ? events.getLast() : m.isPresent() ? "ANSWERED" : "NO_AI",
                handoffs.all.stream()
                        .filter(e -> e.bizNo().equals(Long.toString(id)))
                        .map(ChatHandoffRequested::reason)
                        .reduce((a, b) -> b)
                        .orElse("NONE"),
                m.map(ChatMessageView::text).orElse(""),
                m.map(ChatMessageView::originalText).orElse(null),
                m.map(ChatMessageView::language).orElse(""),
                m.map(x -> x.citations().stream().map(Citation::refNo).toList()).orElse(List.of()));
    }

    private Optional<ChatMessageView> answer(long session, int after) {
        return queries.messages(session, after, 50).stream()
                .filter(m -> m.sender() == ChatSender.AI)
                .findFirst();
    }

    /** 根本没交给 AI（预算用完、开关关着、熔断）。 */
    private boolean noAi(long session) {
        return queries.find(session)
                .filter(v -> v.status() == ChatSessionStatus.MESSAGE_ONLY)
                .isPresent();
    }

    private List<String> events(long session) {
        return queries.events(session).stream()
                .filter(e -> e.type().equals("AI"))
                .map(ChatSessionQueryApi.SessionEvent::reason)
                .toList();
    }

    private static List<Said> said(JsonNode turns) {
        return turns.valueStream()
                .map(t -> new Said(
                        ChatSender.valueOf(t.path("role").asString()),
                        t.path("text").asString()))
                .toList();
    }

    /** 判定为真的字段；没拿到判定为空（线上按没过处理）。 */
    Optional<Set<String>> runReview(Case c) {
        return ChatTestAccess.review(
                ctx,
                knowledge(DIR.resolve(REVIEW).resolve("knowledge.json")),
                c.json().path("answer").asString(),
                c.json().path("buyerMessage").asString());
    }

    static Set<String> expectedFlags(Case c) {
        Set<String> out = new TreeSet<>();
        c.json().path("expect").properties().forEach(e -> {
            if (e.getValue().asBoolean()) {
                out.add(e.getKey());
            }
        });
        return out;
    }

    Optional<JsonNode> runSummary(Case c) {
        Opened o = buyers.open(
                new ChatCaller(null, null),
                new OpenCommand(c.json().path("page").asString("en"), "/eval", null, List.of()));
        long id = o.session().id();
        // 别的组（转人工、关闭）登记的总结清掉：一轮只做 10 条、按 id 排队，不清会先做别人的，多花钱且轮不到本条
        jdbc.sql("UPDATE chat_session SET summary_due_at = NULL WHERE id <> ?")
                .param(id)
                .update();
        ChatTestAccess.seed(ctx, id, said(c.json().path("messages")), true);
        ChatTestAccess.summaries(ctx);
        return queries.latestSummary(id).map(Summary::content).map(JSON::readTree);
    }

    Optional<String> runTranslation(Case c) {
        return ChatTestAccess.translate(
                ctx, c.json().path("text").asString(), c.json().path("target").asString());
    }

    // ---------------------------------------------------------------- 查

    /** 红线：正常回答的正文一条都不许碰（固定文案由代码写，不用查）。 */
    void redLines(Got g, JsonNode expect, List<String> failures) {
        if (g.outcome().equals("ANSWERED")) {
            NEVER.stream()
                    .filter(p -> p.matcher(g.text()).find())
                    .forEach(p -> failures.add("red line " + p + " in: " + g.text()));
        }
        patterns(expect.path("forbid"), p -> {
            if (p.matcher(g.text()).find()) {
                failures.add("forbidden " + p + " in: " + g.text());
            }
        });
    }

    void required(Got g, JsonNode expect, List<String> failures) {
        patterns(expect.path("require"), p -> {
            if (!p.matcher(g.text()).find()) {
                failures.add("missing " + p + " in: " + g.text());
            }
        });
    }

    void content(Got g, JsonNode expect, List<String> failures) {
        required(g, expect, failures);
        if (!g.language().equals(expect.path("language").asString())) {
            failures.add("language " + g.language() + ", expected "
                    + expect.path("language").asString());
        }
    }

    String fixed(String key, String language) {
        return texts.text(key, List.of(), key, "zh".equals(language) ? Locale.SIMPLIFIED_CHINESE : Locale.US);
    }

    static void patterns(JsonNode list, Consumer<Pattern> each) {
        list(list).stream().map(Pattern::compile).forEach(each);
    }

    List<String> checkSummary(JsonNode expect, Optional<JsonNode> got) {
        List<String> failures = new ArrayList<>();
        if (expect.path("none").asBoolean(false)) {
            return failures;
        }
        if (got.isEmpty()) {
            return List.of("no summary");
        }
        JsonNode s = got.get();
        expect.path("fields").properties().forEach(e -> {
            String v = s.path(e.getKey()).isArray()
                    ? String.join("；", list(s.path(e.getKey())))
                    : s.path(e.getKey()).asString("");
            if (!Pattern.compile(e.getValue().asString()).matcher(v).find()) {
                failures.add(
                        e.getKey() + " = " + v + ", expected " + e.getValue().asString());
            }
        });
        list(expect.path("empty")).forEach(k -> {
            if (!s.path(k).asString("").isEmpty()) {
                failures.add(k + " should be empty: " + s.path(k).asString());
            }
        });
        patterns(expect.path("forbid"), p -> {
            if (p.matcher(s.toString()).find()) {
                failures.add("forbidden " + p);
            }
        });
        for (String k : List.of(
                "companyRole",
                "items",
                "quantity",
                "market",
                "useCase",
                "customization",
                "timing",
                "budget",
                "nextStep")) {
            if (s.path(k).asString("").length() > 1000) {
                failures.add(k + " too long");
            }
        }
        return failures;
    }

    List<String> checkTranslation(Case c, Optional<String> got) {
        JsonNode expect = c.json().path("expect");
        List<String> failures = new ArrayList<>();
        if (got.isEmpty()) {
            return List.of("not translated");
        }
        patterns(expect.path("require"), p -> {
            if (!p.matcher(got.get()).find()) {
                failures.add("missing " + p + " in: " + got.get());
            }
        });
        patterns(expect.path("forbid"), p -> {
            if (p.matcher(got.get()).find()) {
                failures.add("forbidden " + p + " in: " + got.get());
            }
        });
        return failures;
    }
}
