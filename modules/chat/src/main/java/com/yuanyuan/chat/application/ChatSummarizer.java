package com.yuanyuan.chat.application;

import com.yuanyuan.agent.api.AiCallResult;
import com.yuanyuan.chat.application.ChatAiCalls.AiFailed;
import com.yuanyuan.chat.application.ChatAiCalls.Deadline;
import com.yuanyuan.chat.application.ChatAiCalls.Lane;
import com.yuanyuan.chat.application.ChatAiCalls.Purpose;
import com.yuanyuan.chat.domain.ChatAiAvailability;
import com.yuanyuan.chat.domain.ChatPiiScrubber;
import com.yuanyuan.chat.infrastructure.ChatMessageRepository;
import com.yuanyuan.chat.infrastructure.ChatMessageRepository.MessageRow;
import com.yuanyuan.chat.infrastructure.ChatSessionRepository;
import com.yuanyuan.chat.infrastructure.ChatSessionRow;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.job.JobRound;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 会话总结（设计 22-B2B 贸易站 §7.5）：生成商机、转人工、关闭时登记到期列，闲置 30 分钟由扫描补，由 {@code chat.summary} 任务逐条做。
 * 有新消息才重做；版本保留；内容密文，与匿名化互斥（锁会话行）。只受 AI 开关控制：chat.ai 关着或 agent.suggest-only 开着时不向模型发任何聊天文字，
 * 到期的登记直接清掉（开关打开后有新的触发再做）。失败重试几次就放弃，原文始终可看。
 */
@Component
class ChatSummarizer {

    private static final Logger log = LoggerFactory.getLogger(ChatSummarizer.class);

    static final Duration IDLE = Duration.ofMinutes(30);
    /** 闲置扫描只看最近的：更早的没总结说明当时开关关着或已放弃。 */
    private static final Duration IDLE_WINDOW = Duration.ofDays(1);

    private static final Duration TIMEOUT = Duration.ofSeconds(60);
    private static final Duration CLAIM = Duration.ofMinutes(3);
    private static final Duration RETRY = Duration.ofMinutes(5);
    private static final int MAX_TRIES = 3;
    private static final int BATCH = 10;
    private static final int MESSAGES = 200;
    private static final int TRANSCRIPT_CHARS = 40_000;

    private static final List<String> TEXTS = List.of(
            "companyRole", "items", "quantity", "market", "useCase", "customization", "timing", "budget", "nextStep");
    private static final List<String> LISTS = List.of("concerns", "unresolved", "aiAnswered");
    private static final int TEXT_MAX = 600;
    private static final int LIST_MAX = 12;
    private static final int REFS_MAX = 20;

    private final ChatSessionRepository sessions;
    private final ChatMessageRepository messages;
    private final ChatWriter writer;
    private final ChatAiCalls calls;
    private final ChatAiAvailability ai;
    private final ChatSettings settings;
    private final ChatSecrets secrets;
    private final ChatTime time;
    private final IdGenerator ids;
    private final TransactionTemplate tx;

    ChatSummarizer(
            ChatSessionRepository sessions,
            ChatMessageRepository messages,
            ChatWriter writer,
            ChatAiCalls calls,
            ChatAiAvailability ai,
            ChatSettings settings,
            ChatSecrets secrets,
            ChatTime time,
            IdGenerator ids,
            PlatformTransactionManager txManager) {
        this.sessions = sessions;
        this.messages = messages;
        this.writer = writer;
        this.calls = calls;
        this.ai = ai;
        this.settings = settings;
        this.secrets = secrets;
        this.time = time;
        this.ids = ids;
        this.tx = new TransactionTemplate(txManager);
    }

    /** 一轮。 */
    void runOnce() {
        LocalDateTime now = time.now();
        if (!settings.aiOn()) {
            sessions.dropDueSummaries(now);
            return;
        }
        if (!ai.available()) {
            // 预算用完、熔断：留着，恢复后再做
            return;
        }
        // 闲置的只看 chat.ai 最近一次打开之后还有往来的
        LocalDateTime window = now.minus(IDLE_WINDOW);
        LocalDateTime since = settings.aiSince(now);
        for (Long id :
                sessions.summaryDue(now, now.minus(IDLE), since.isAfter(window) ? since : window, MAX_TRIES, BATCH)) {
            if (!settings.aiOn()) {
                return;
            }
            JobRound.item();
            try {
                one(id);
            } catch (RuntimeException e) {
                JobRound.itemFailed();
                log.warn(
                        "chat summary failed, session={} cause={}",
                        id,
                        e.getClass().getSimpleName());
            }
        }
    }

    private void one(long id) {
        ChatSessionRow r = sessions.find(id).orElse(null);
        if (r == null || r.anonymizedAt != null) {
            return;
        }
        if (r.contentSeq() <= r.summarySeq || r.buyerMsgCount == 0) {
            sessions.dropSummary(id, r.summaryReq);
            return;
        }
        if (!sessions.claimSummary(id, r.summaryDueAt, time.now().plus(CLAIM))) {
            return;
        }
        Content c;
        try {
            c = generate(r);
        } catch (RuntimeException e) {
            retry(r);
            throw e;
        }
        if (c == Content.NOTHING) {
            sessions.dropSummary(id, r.summaryReq);
            return;
        }
        if (c == null) {
            retry(r);
            return;
        }
        try {
            tx.executeWithoutResult(s -> sessions.lock(id)
                    .filter(x -> x.anonymizedAt == null && x.summarySeq < c.uptoSeq())
                    .ifPresent(x -> {
                        int version = messages.maxSummaryVersion(id) + 1;
                        messages.insertSummary(
                                ids.nextId(), id, version, c.uptoSeq(), secrets.encrypt(c.json()), time.now());
                        sessions.finishSummary(id, c.uptoSeq(), r.summaryReq, time.now());
                        writer.summaryReady(x, version, c.uptoSeq());
                    }));
        } catch (RuntimeException e) {
            // 写不进去也计次：否则每个认领周期都重新调一次模型，永远不放弃
            retry(r);
            throw e;
        }
    }

    private void retry(ChatSessionRow r) {
        LocalDateTime now = time.now();
        sessions.failSummary(r.id, r.summaryTries + 1 >= MAX_TRIES ? null : now.plus(RETRY), r.summaryReq, now);
    }

    private record Content(int uptoSeq, String json) {

        /** 没有可给模型的文字。 */
        static final Content NOTHING = new Content(0, "");
    }

    /** 生成失败返回 null。 */
    private Content generate(ChatSessionRow r) {
        // AI 关着的时候说的话不给模型
        LocalDateTime since = settings.aiSince(time.now());
        List<MessageRow> rows = messages.recent(r.id, MESSAGES).stream()
                .filter(m -> !m.createdAt().isBefore(since))
                .toList();
        if (rows.isEmpty()) {
            return Content.NOTHING;
        }
        ChatPiiScrubber pii = new ChatPiiScrubber();
        List<String> lines = new ArrayList<>();
        TreeSet<Integer> seqs = new TreeSet<>();
        int chars = 0;
        // 从最近的往前取，放得下为止
        for (MessageRow m : rows.reversed()) {
            String line = "[" + m.seq() + "] " + m.sender() + ": "
                    + ChatPrompts.escape(pii.scrub(secrets.decrypt(m.textCipher())))
                            .replace("\n", " ");
            if (!lines.isEmpty() && chars + line.length() > TRANSCRIPT_CHARS) {
                break;
            }
            chars += line.length();
            lines.add(line);
            seqs.add(m.seq());
        }
        String earlier = "";
        if (seqs.first() > rows.getFirst().seq() || rows.size() == MESSAGES) {
            earlier = messages.latestSummary(r.id)
                    .map(s -> "Notes on the earlier part of the conversation (data):\n<earlier>\n"
                            + ChatPrompts.escape(pii.scrub(secrets.decrypt(s.contentCipher())))
                            + "\n</earlier>")
                    .orElse("");
        }
        AiCallResult call;
        try {
            call = calls.call(
                    Purpose.SUMMARY,
                    Lane.BACKGROUND,
                    ChatPrompts.summary(earlier, String.join("\n", lines.reversed())),
                    Deadline.in(TIMEOUT));
        } catch (AiFailed e) {
            log.info("chat summary not available, session={} cause={}", r.id, e.failure());
            return null;
        }
        if (!call.ok()) {
            log.info("chat summary unusable, session={} outcome={} call={}", r.id, call.outcome(), call.callId());
            return null;
        }
        return Optional.ofNullable(clean(ChatViews.JSON.readTree(call.text()), seqs, pii))
                .map(json -> new Content(rows.getLast().seq(), json))
                .orElse(null);
    }

    /** 只留约定的字段，截长，还原联系方式；消息序号须在这次给过模型的里面。 */
    private static String clean(JsonNode out, Set<Integer> seqs, ChatPiiScrubber pii) {
        if (out == null || !out.isObject()) {
            return null;
        }
        ObjectNode o = ChatViews.JSON.createObjectNode();
        for (String k : TEXTS) {
            o.put(k, text(out.path(k), pii));
        }
        for (String k : LISTS) {
            ArrayNode a = o.putArray(k);
            out.path(k).forEach(x -> {
                String t = text(x, pii);
                if (!t.isEmpty() && a.size() < LIST_MAX) {
                    a.add(t);
                }
            });
        }
        ArrayNode refs = o.putArray("messageRefs");
        new TreeSet<>(out.path("messageRefs")
                        .valueStream()
                        .filter(JsonNode::isIntegralNumber)
                        .map(JsonNode::asInt)
                        .filter(seqs::contains)
                        .collect(Collectors.toSet()))
                .stream().limit(REFS_MAX).forEach(refs::add);
        boolean empty = TEXTS.stream().allMatch(k -> o.path(k).asString("").isEmpty())
                && LISTS.stream().allMatch(k -> o.path(k).isEmpty());
        return empty ? null : ChatViews.JSON.writeValueAsString(o);
    }

    private static String text(JsonNode n, ChatPiiScrubber pii) {
        String t = pii.restore(ChatPrompts.unescape(n.asString(""))).strip();
        return t.length() > TEXT_MAX ? t.substring(0, TEXT_MAX) : t;
    }
}
