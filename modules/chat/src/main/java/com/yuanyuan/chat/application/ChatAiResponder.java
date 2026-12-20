package com.yuanyuan.chat.application;

import com.yuanyuan.agent.api.AiCallResult;
import com.yuanyuan.agent.api.AiOutcome;
import com.yuanyuan.agent.api.AiTurn;
import com.yuanyuan.chat.api.ChatHandoffReason;
import com.yuanyuan.chat.api.ChatKnowledgeSource;
import com.yuanyuan.chat.api.ChatKnowledgeSource.Item;
import com.yuanyuan.chat.api.ChatMessageView.Citation;
import com.yuanyuan.chat.api.ChatSender;
import com.yuanyuan.chat.api.ChatSessionStatus;
import com.yuanyuan.chat.application.ChatAiBreaker.Use;
import com.yuanyuan.chat.application.ChatAiCalls.AiFailed;
import com.yuanyuan.chat.application.ChatAiCalls.Deadline;
import com.yuanyuan.chat.application.ChatAiCalls.Failure;
import com.yuanyuan.chat.application.ChatAiCalls.Lane;
import com.yuanyuan.chat.application.ChatAiCalls.Purpose;
import com.yuanyuan.chat.application.ChatReviewer.Review;
import com.yuanyuan.chat.application.ChatWriter.Actor;
import com.yuanyuan.chat.application.ChatWriter.Extras;
import com.yuanyuan.chat.domain.ChatHandoffKeywords;
import com.yuanyuan.chat.domain.ChatLanguages;
import com.yuanyuan.chat.domain.ChatPiiScrubber;
import com.yuanyuan.chat.domain.ChatReplyRules;
import com.yuanyuan.chat.domain.ChatReplyRules.Draft;
import com.yuanyuan.chat.domain.ChatReplyRules.Facts;
import com.yuanyuan.chat.domain.ChatReplyRules.Result;
import com.yuanyuan.chat.domain.ChatReplyRules.Violation;
import com.yuanyuan.chat.domain.ChatRoutingPolicy;
import com.yuanyuan.chat.domain.ChatRoutingPolicy.Event;
import com.yuanyuan.chat.infrastructure.ChatMessageRepository;
import com.yuanyuan.chat.infrastructure.ChatMessageRepository.MessageRow;
import com.yuanyuan.chat.infrastructure.ChatSessionRepository;
import com.yuanyuan.chat.infrastructure.ChatSessionRow;
import com.yuanyuan.chat.infrastructure.ChatVisitorRepository;
import com.yuanyuan.common.i18n.ShopMessages;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * AI 接待（设计 22-B2B 贸易站 §6.2、§7）：买家的话提交后安静一小段时间，认领一轮，调模型（事务外、限时），过 {@link ChatReplyRules}
 * 与 {@link ChatReviewer} 两层检查，锁行复核后写回。AI 没有任何工具，这里是它唯一的出口。
 *
 * <p>作废：写回时会话不再由 AI 接待、买家又发了消息、认领已被取代、开关关了，都不发。买家又发消息会触发新一轮，所以不会没人答。
 * 一轮的去向：发出回答（可同时转人工）；固定文案 + 转人工（两次没过检查、拒答、输入里有个人信息）；AI 不可用（故障、超时、预算、轮数上限、开关）→
 * 转人工或留言。原因不给买家看，记在会话事件里。
 */
@Component
class ChatAiResponder {

    private static final Logger log = LoggerFactory.getLogger(ChatAiResponder.class);

    /** 历史最多这么多条；更早的用上一版总结代替。 */
    private static final int HISTORY = 30;
    /** 买家这一轮最多取最近几条、合计多少字。 */
    private static final int PENDING = 10;

    private static final int PENDING_CHARS = 8000;
    /** 同一条消息的认领超过这么多次仍没写回，按 AI 不可用处理。 */
    static final int MAX_TRIES = 2;
    /** 认领比一轮的时限多留的时间（写回）。 */
    private static final Duration CLAIM_MARGIN = Duration.ofSeconds(10);

    /** 剩下的时间放得下一次回答加一次复核才重写。 */
    private static final Duration RETRY_MIN = Duration.ofSeconds(10);

    private static final Set<String> COMMERCIAL = Set.of("PRICING", "CONTRACT", "PAYMENT", "CLAIM");
    private static final Pattern DIGITS = Pattern.compile("\\d+");

    private final ChatSessionRepository sessions;
    private final ChatMessageRepository messages;
    private final ChatVisitorRepository visitors;
    private final ObjectProvider<ChatKnowledgeSource> knowledge;
    private final ChatWriter writer;
    private final ChatAiCalls calls;
    private final ChatAiBreaker breaker;
    private final ChatReviewer reviewer;
    private final ChatTranslator translator;
    private final ChatSettings settings;
    private final ChatAiIpQuota ipQuota;
    private final ChatSecrets secrets;
    private final ShopMessages texts;
    private final ChatTime time;
    private final MeterRegistry meters;
    private final TransactionTemplate tx;
    private final ChatAiRounds<ChatSessionRow> rounds = new ChatAiRounds<>(
            this::awaitQuiet,
            this::claimAndAnswer,
            (sessionId, body) ->
                    Thread.ofVirtual().name("chat-ai-round-" + sessionId).start(body),
            this::roundFailed);
    private volatile ChatCatalogPrompt prompt;

    ChatAiResponder(
            ChatSessionRepository sessions,
            ChatMessageRepository messages,
            ChatVisitorRepository visitors,
            ObjectProvider<ChatKnowledgeSource> knowledge,
            ChatWriter writer,
            ChatAiCalls calls,
            ChatAiBreaker breaker,
            ChatReviewer reviewer,
            ChatTranslator translator,
            ChatSettings settings,
            ChatAiIpQuota ipQuota,
            ChatSecrets secrets,
            ShopMessages texts,
            ChatTime time,
            MeterRegistry meters,
            PlatformTransactionManager txManager) {
        this.sessions = sessions;
        this.messages = messages;
        this.visitors = visitors;
        this.knowledge = knowledge;
        this.writer = writer;
        this.calls = calls;
        this.breaker = breaker;
        this.reviewer = reviewer;
        this.translator = translator;
        this.settings = settings;
        this.ipQuota = ipQuota;
        this.secrets = secrets;
        this.texts = texts;
        this.time = time;
        this.meters = meters;
        this.tx = new TransactionTemplate(txManager);
    }

    // ---------------------------------------------------------------- 触发与认领

    /** 有一条等 AI 回答的买家消息：开关关着不动（由路由与扫描处理）。同会话已有线程在等安静期时只更新序号（{@link ChatAiRounds}）。 */
    void due(long sessionId, int buyerSeq) {
        if (!settings.aiOn()) {
            return;
        }
        rounds.trigger(sessionId, buyerSeq);
    }

    private void roundFailed(long sessionId, Throwable e) {
        // 认领到期后由扫描重排
        log.error(
                "chat ai round failed, session={} cause={}",
                sessionId,
                e.getClass().getName());
        count("error");
    }

    /** @param seq 认领的买家消息序号；@param tryNo 第几次 */
    private record Claim(long sessionId, int seq, int tryNo) {}

    /** 等到买家安静下来；期间又有新消息的让给它触发的那一轮（返回 null）。 */
    private ChatSessionRow awaitQuiet(long sessionId, int buyerSeq) throws InterruptedException {
        while (true) {
            ChatSessionRow r = sessions.find(sessionId).orElse(null);
            if (r == null || !waiting(r) || r.lastBuyerSeq != buyerSeq) {
                return null;
            }
            LocalDateTime quietAt = r.lastBuyerAt.plus(settings.aiQuiet());
            long wait = Duration.between(time.now(), quietAt).toMillis();
            if (wait <= 0) {
                return r;
            }
            Thread.sleep(wait);
        }
    }

    /** 安静期过后认领一轮并回答；{@code r} 是安静期结束时读到的会话行。 */
    private void claimAndAnswer(long sessionId, int buyerSeq, ChatSessionRow r) {
        LocalDateTime now = time.now();
        if (r.aiClaimSeq == buyerSeq && r.aiClaimUntil != null && r.aiClaimUntil.isAfter(now)) {
            // 这条正有人在答
            return;
        }
        Claim claim = new Claim(sessionId, buyerSeq, r.aiClaimSeq == buyerSeq ? r.aiClaimTry + 1 : 1);
        if (!writer.aiUsable(r, now)) {
            unavailable(claim, r.aiTurns >= settings.aiSessionTurns() ? "SESSION_LIMIT" : "OFF", false);
            return;
        }
        if (!sessions.claimAi(
                sessionId,
                buyerSeq,
                r.aiClaimSeq,
                r.aiClaimTry,
                settings.aiSessionTurns(),
                now,
                now.plus(settings.aiTimeout()).plus(CLAIM_MARGIN))) {
            return;
        }
        if (visitorLimited(r)) {
            unavailable(claim, "VISITOR_LIMIT", true);
            return;
        }
        int ipDaily = settings.aiIpDaily();
        if (ipDaily > 0 && !ipQuota.count(r.id, ipDaily)) {
            // 换访客凭证绕不过：清 Cookie 就是新访客
            unavailable(claim, "IP_LIMIT", true);
            return;
        }
        answer(claim, Deadline.in(settings.aiTimeout()));
    }

    private static boolean waiting(ChatSessionRow r) {
        return ChatSessionStatus.AI_ACTIVE.name().equals(r.status) && r.unanswered() && r.anonymizedAt == null;
    }

    private boolean visitorLimited(ChatSessionRow r) {
        int max = settings.aiVisitorDaily();
        LocalDate today = time.now().toLocalDate();
        if (max == 0 || (r.contactId != null && visitors.aiTurnsOfContact(r.contactId, today) >= max)) {
            return true;
        }
        return r.visitorId != null && !visitors.countAiTurn(r.visitorId, today, max);
    }

    // ---------------------------------------------------------------- 一轮

    /** 一轮要发出去的东西。 */
    private record Reply(
            String text,
            Extras extras,
            ChatHandoffReason handoff,
            boolean unresolved,
            boolean newTopic,
            String outcome,
            Reviews reviews) {

        Reply with(Reviews r) {
            return new Reply(text, extras, handoff, unresolved, newTopic, outcome, r);
        }
    }

    /** 这一轮里复核拦下的稿数：判定为真的、没拿到判定的（后台报表按会话事件统计）。 */
    private record Reviews(int flagged, int noVerdict) {

        static final Reviews NONE = new Reviews(0, 0);

        Reviews blocked(Review review) {
            return review.verdict().isPresent()
                    ? new Reviews(flagged + 1, noVerdict)
                    : new Reviews(flagged, noVerdict + 1);
        }
    }

    private record Input(
            String message,
            List<AiTurn> history,
            String context,
            String buyerText,
            ChatPiiScrubber pii,
            String language) {}

    private void answer(Claim claim, Deadline deadline) {
        Reply reply;
        try {
            ChatCatalogPrompt kb = prompt();
            Input in = input(claim, kb);
            if (in == null) {
                count("void");
                return;
            }
            reply = compose(claim, in, kb, deadline);
            if (reply == null) {
                count("void");
                return;
            }
        } catch (AiFailed e) {
            switch (e.failure()) {
                case TIMEOUT, UNAVAILABLE -> {
                    if (!e.queued()) {
                        breaker.failure(Use.REPLY, e.failure().name());
                    }
                }
                case PII -> {
                    meters.counter("shop.chat.ai.pii.blocked").increment();
                    fixed(claim, "PII");
                    return;
                }
                case DISABLED, BUDGET -> {
                    // 不是服务商的问题
                }
            }
            unavailable(claim, e.failure().name(), false);
            return;
        } catch (RuntimeException e) {
            // 读库、知识、解析出错：买家在等，不等认领到期
            log.error(
                    "chat ai answer failed, session={} cause={}",
                    claim.sessionId(),
                    e.getClass().getName());
            unavailable(claim, "ERROR", false);
            return;
        }
        write(claim, reply);
    }

    private ChatCatalogPrompt prompt() throws AiFailed {
        ChatKnowledgeSource source = knowledge.getIfAvailable();
        if (source == null) {
            throw new AiFailed(Failure.UNAVAILABLE);
        }
        var k = source.load();
        ChatCatalogPrompt p = prompt;
        if (p == null || !p.version().equals(k.version())) {
            p = new ChatCatalogPrompt(k);
            prompt = p;
        }
        return p;
    }

    /** 途中已经作废（又有新消息、被接管、关闭）的返回 null，不再花钱复核与重写。 */
    private Reply compose(Claim claim, Input in, ChatCatalogPrompt kb, Deadline deadline) throws AiFailed {
        Facts facts = kb.facts(settings.aiBlockedTerms());
        String feedback = "";
        int invalid = 0;
        // 上一稿没过检查；true = 只因承诺性说法
        Boolean commercial = null;
        Reviews reviews = Reviews.NONE;
        String language = in.language();
        for (int attempt = 0; attempt < 2; attempt++) {
            if (attempt > 0 && deadline.left() < RETRY_MIN.toNanos()) {
                break;
            }
            AiCallResult call;
            try {
                call = calls.call(
                        Purpose.REPLY,
                        Lane.REPLY,
                        ChatPrompts.reply(kb.catalog(), kb.kb(), in.context(), feedback, in.message(), in.history()),
                        deadline);
            } catch (AiFailed e) {
                if (commercial != null && e.failure() == Failure.TIMEOUT) {
                    // 第一稿没过检查、重写没赶上：按没过处理，不算 AI 故障
                    break;
                }
                throw e;
            }
            if (call.outcome() == AiOutcome.REFUSED) {
                breaker.success(Use.REPLY);
                count("refused");
                return fixedReply("FALLBACK", language, ChatHandoffReason.AI_NEEDS_HUMAN, "REFUSED")
                        .with(reviews);
            }
            JsonNode out = call.ok() ? parse(call.text()) : null;
            if (out == null) {
                invalid++;
                feedback = "Your previous output was not valid. Follow the JSON format exactly.";
                continue;
            }
            breaker.success(Use.REPLY);
            String buyerLanguage = ChatLanguages.primary(out.path("language").asString(""), in.language());
            language = "zh".equals(buyerLanguage) ? "zh" : "en";
            List<String> refs = new ArrayList<>();
            out.path("citedRefs").forEach(x -> refs.add(x.asString("")));
            Result checked = check(in, out.path("answer").asString(""), buyerLanguage, refs, facts);
            if (!checked.passed()) {
                commercial = checked.onlyCommercial();
                feedback = feedback(checked.violations());
                checked.violations()
                        .forEach(v -> meters.counter("shop.chat.ai.rule.hits", "rule", v.name())
                                .increment());
                continue;
            }
            if (!stillCurrent(claim)) {
                return null;
            }
            Review review = reviewer.review(kb, checked.text(), in.message(), deadline);
            if (!review.passed()) {
                reviews = reviews.blocked(review);
                commercial = review.onlyCommercial();
                if (!review.retry()) {
                    break;
                }
                if (!stillCurrent(claim)) {
                    return null;
                }
                feedback = REVIEW_FEEDBACK;
                continue;
            }
            return reply(in, kb, out, checked, buyerLanguage, facts, deadline).with(reviews);
        }
        if (commercial == null) {
            // 两次都不合法：模型或接口的问题
            breaker.failure(Use.REPLY, "INVALID_OUTPUT x" + invalid);
            return fixedReply("FALLBACK", language, ChatHandoffReason.AI_NEEDS_HUMAN, "INVALID_OUTPUT");
        }
        Reply blocked = commercial
                ? fixedReply("NEEDS_CONFIRMATION", language, ChatHandoffReason.COMMERCIAL_TERMS, "BLOCKED")
                : fixedReply("FALLBACK", language, ChatHandoffReason.AI_NEEDS_HUMAN, "BLOCKED");
        return blocked.with(reviews);
    }

    /**
     * 查的是要发出去的样子：占位符一律换成泛称，买家写的任何文字都不会经它回到回答里。
     * 检查本身出错（正则栈溢出之类）按没过处理，走固定文案。
     */
    private Result check(Input in, String answer, String buyerLanguage, List<String> refs, Facts facts) {
        try {
            boolean zh = "zh".equals(ChatLanguages.detect(answer, "en"));
            return ChatReplyRules.check(new Draft(ChatPiiScrubber.generic(answer, zh), buyerLanguage, refs), facts);
        } catch (RuntimeException | StackOverflowError e) {
            log.error("chat reply check failed: {}", e.getClass().getName());
            count("check_error");
            return new Result("", "en", List.of(), EnumSet.of(Violation.INTERNAL));
        }
    }

    private Reply reply(
            Input in,
            ChatCatalogPrompt kb,
            JsonNode out,
            Result checked,
            String buyerLanguage,
            Facts facts,
            Deadline deadline) {
        String text = checked.text();
        String language = checked.language();
        String original = null;
        if (!"en".equals(buyerLanguage) && !"zh".equals(buyerLanguage) && settings.translateOn()) {
            String english = text;
            Optional<String> translated = translator
                    .translate(english, buyerLanguage, Lane.REPLY, deadline)
                    .filter(t -> sameNumbers(english, t) && ChatReplyRules.cleanTranslation(t, facts));
            if (translated.isPresent()) {
                original = english;
                text = translated.get();
                language = buyerLanguage;
            }
        }
        List<Citation> citations = checked.refs().stream()
                .map(kb::byRef)
                .flatMap(Optional::stream)
                .map(i -> new Citation(i.refNo(), i.slug(), i.title()))
                .toList();
        String state = out.path("buyerState").asString("");
        boolean unresolved = "UNRESOLVED".equals(state) || ChatHandoffKeywords.unresolved(in.buyerText());
        return new Reply(
                text,
                new Extras(language, Map.of(), original, citations, false),
                handoff(in, out),
                unresolved,
                "NEW_TOPIC".equals(state),
                "ANSWERED",
                Reviews.NONE);
    }

    /** 译文里不许出现原文没有的数字：译完不再过规则，这一条兜底。 */
    private static boolean sameNumbers(String source, String translated) {
        Set<String> known = new HashSet<>();
        Matcher m = DIGITS.matcher(source);
        while (m.find()) {
            known.add(m.group());
        }
        m = DIGITS.matcher(translated);
        while (m.find()) {
            if (!known.contains(m.group())) {
                return false;
            }
        }
        return true;
    }

    private static ChatHandoffReason handoff(Input in, JsonNode out) {
        Optional<ChatHandoffReason> keyword = ChatHandoffKeywords.reason(in.buyerText());
        boolean needsHuman = out.path("needsHuman").asBoolean(false);
        String reason = out.path("handoffReason").asString("");
        if ((keyword.isPresent() && keyword.get().byBuyer()) || (needsHuman && "REQUESTED".equals(reason))) {
            return ChatHandoffReason.BUYER_REQUEST;
        }
        if (COMMERCIAL.contains(out.path("intent").asString("")) || (needsHuman && COMMERCIAL.contains(reason))) {
            return ChatHandoffReason.COMMERCIAL_TERMS;
        }
        return keyword.orElse(needsHuman ? ChatHandoffReason.AI_NEEDS_HUMAN : null);
    }

    /** 只说类别：复核写的理由不回传，免得它复述的内容变成指令。 */
    private static final String REVIEW_FEEDBACK =
            "Your previous draft was rejected (it accepted, promised, hinted at or claimed something that is not published)."
                    + " Write a new, shorter answer: do not agree to or comment on price, discounts, anything free, timing, availability,"
                    + " compliance, minimum order, payment, returns or exclusivity, do not say that anything was already done, do not say"
                    + " where goods come from; say the team will confirm in writing, and ask what you need to know.";

    private static String feedback(Set<Violation> violations) {
        return "Your previous draft was rejected ("
                + violations.stream()
                        .map(v -> v.name().toLowerCase(java.util.Locale.ROOT))
                        .sorted()
                        .collect(Collectors.joining(", "))
                + "). Write a new, shorter answer that follows every rule: no amounts, dates, time spans, availability or compliance statements"
                + " unless they are written word for word in the sources (cite the product), every number with its unit, no factories, suppliers"
                + " or places of origin, no internal terms, only references from the catalog.";
    }

    private static JsonNode parse(String text) {
        try {
            JsonNode n = ChatViews.JSON.readTree(text);
            return n != null && n.isObject() ? n : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- 输入

    /** 读会话与消息；已经不是这一轮了返回 null。 */
    private Input input(Claim claim, ChatCatalogPrompt kb) {
        ChatSessionRow r = sessions.find(claim.sessionId()).orElse(null);
        if (r == null || !current(r, claim)) {
            return null;
        }
        // AI 关着的时候说的话不给模型，这一轮最后一条除外（它就是现在发的）
        LocalDateTime since = settings.aiSince(time.now());
        List<MessageRow> all = messages.recent(r.id, HISTORY + PENDING).stream()
                .filter(m -> m.seq() == r.lastBuyerSeq || !m.createdAt().isBefore(since))
                .toList();
        List<MessageRow> pending = all.stream()
                .filter(m -> m.seq() > r.lastReplySeq && ChatSender.BUYER.name().equals(m.sender()))
                .toList();
        pending = pending.subList(Math.max(0, pending.size() - PENDING), pending.size());
        if (pending.isEmpty()) {
            return null;
        }
        int first = pending.getFirst().seq();
        List<MessageRow> older = all.stream().filter(m -> m.seq() < first).toList();
        older = older.subList(Math.max(0, older.size() - HISTORY), older.size());

        ChatPiiScrubber pii = new ChatPiiScrubber();
        List<AiTurn> history = history(older, pii);
        String buyerText =
                pending.stream().map(m -> secrets.decrypt(m.textCipher())).collect(Collectors.joining("\n"));
        if (buyerText.length() > PENDING_CHARS) {
            buyerText = buyerText.substring(buyerText.length() - PENDING_CHARS);
        }
        String scrubbed = pii.scrub(buyerText);
        int oldest = older.isEmpty() ? first : older.getFirst().seq();
        return new Input(
                ChatPrompts.escape(scrubbed),
                history,
                context(r, kb, oldest, pii),
                buyerText,
                pii,
                ChatLanguages.detect(buyerText, r.language).equals("zh") ? "zh" : "en");
    }

    /** 买家的话包在标签里；连续同角色合并，开头不是买家的去掉；末条一定是助手（买家末条另放）。 */
    private List<AiTurn> history(List<MessageRow> rows, ChatPiiScrubber pii) {
        List<AiTurn> out = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        AiTurn.Role role = null;
        for (MessageRow m : rows) {
            AiTurn.Role next = ChatSender.BUYER.name().equals(m.sender()) ? AiTurn.Role.USER : AiTurn.Role.ASSISTANT;
            if (role == null && next == AiTurn.Role.ASSISTANT) {
                continue;
            }
            String original = secrets.decrypt(m.originalCipher());
            String body = ChatPrompts.escape(pii.scrub(original == null ? secrets.decrypt(m.textCipher()) : original));
            if (next == AiTurn.Role.USER) {
                body = "<buyer_message>\n" + body + "\n</buyer_message>";
            }
            if (next != role && role != null) {
                out.add(new AiTurn(role, text.toString()));
                text.setLength(0);
            }
            text.append(text.isEmpty() ? "" : "\n").append(body);
            role = next;
        }
        if (role == AiTurn.Role.ASSISTANT) {
            out.add(new AiTurn(role, text.toString()));
        }
        // 以买家的话结尾的不放：会与末条连续同角色。那些话都在这一轮里（没人回过的买家消息不会早于它）
        return out;
    }

    /** 当前商品、选品清单、页面语言；历史放不下时带上一版总结。都不是指令。 */
    private String context(ChatSessionRow r, ChatCatalogPrompt kb, int oldestSeq, ChatPiiScrubber pii) {
        StringBuilder sb = new StringBuilder("Page language: ").append(ChatLanguages.name(r.language));
        kb.bySlug(r.listingSlug)
                .ifPresent(i -> sb.append("\nProduct on the page: ").append(label(i)));
        String list = ChatViews.slugs(r.listSlugs).stream()
                .map(kb::bySlug)
                .flatMap(Optional::stream)
                .map(ChatAiResponder::label)
                .collect(Collectors.joining("; "));
        if (!list.isEmpty()) {
            sb.append("\nSelection list: ").append(list);
        }
        if (oldestSeq > 1) {
            messages.latestSummary(r.id)
                    .ifPresent(s -> sb.append("\n<earlier_summary>\n")
                            .append(ChatPrompts.escape(pii.scrub(secrets.decrypt(s.contentCipher()))))
                            .append("\n</earlier_summary>"));
        }
        return sb.toString();
    }

    private static String label(Item i) {
        return i.refNo() + " " + ChatPrompts.escape(ChatCatalogPrompt.title(i));
    }

    // ---------------------------------------------------------------- 写回

    private static boolean current(ChatSessionRow r, Claim c) {
        return waiting(r) && r.lastBuyerSeq == c.seq() && r.aiClaimSeq == c.seq() && r.aiClaimTry == c.tryNo();
    }

    private boolean stillCurrent(Claim claim) {
        return sessions.find(claim.sessionId()).filter(r -> current(r, claim)).isPresent();
    }

    private void write(Claim claim, Reply reply) {
        String outcome = tx.execute(s -> {
            ChatSessionRow r = sessions.lock(claim.sessionId()).orElse(null);
            if (r == null || !current(r, claim)) {
                return "void";
            }
            if (!settings.enabled() || !settings.aiOn()) {
                // 回答途中关了开关：不发，停答
                fail(r, "OFF");
                return "unavailable";
            }
            for (int i = 0; i < reply.reviews().flagged(); i++) {
                writer.event(r, "AI_REVIEW", "FLAGGED", Actor.AI);
            }
            for (int i = 0; i < reply.reviews().noVerdict(); i++) {
                writer.event(r, "AI_REVIEW", "NO_VERDICT", Actor.AI);
            }
            writer.append(r, ChatSender.AI, null, null, reply.text(), reply.extras());
            ChatHandoffReason handoff = reply.handoff();
            boolean cited = !reply.extras().citations().isEmpty();
            int unresolved =
                    ChatRoutingPolicy.unresolvedCount(r.unresolvedCount, reply.unresolved(), false, reply.newTopic());
            if (handoff == null && ChatRoutingPolicy.unresolvedHandoff(unresolved)) {
                handoff = ChatHandoffReason.UNRESOLVED;
            }
            // 转了人工，或这次答得有出处：重新计
            r.unresolvedCount =
                    handoff != null ? 0 : ChatRoutingPolicy.unresolvedCount(unresolved, false, cited, false);
            if (!"ANSWERED".equals(reply.outcome())) {
                writer.event(r, "AI", reply.outcome(), Actor.AI);
            }
            if (handoff != null) {
                writer.route(r, Event.HANDOFF, handoff, Actor.AI);
            }
            writer.save(r);
            return reply.outcome().toLowerCase(java.util.Locale.ROOT);
        });
        count(outcome);
    }

    /** 固定文案 + 转人工（会话语言）。 */
    private void fixed(Claim claim, String cause) {
        String language = sessions.find(claim.sessionId()).map(r -> r.language).orElse("en");
        write(claim, fixedReply("FALLBACK", language, ChatHandoffReason.AI_NEEDS_HUMAN, cause));
    }

    private Reply fixedReply(String key, String language, ChatHandoffReason handoff, String outcome) {
        String text = texts.text("CHAT_AI." + key, List.of(), key, ChatViews.locale(language));
        return new Reply(
                text,
                new Extras(language, Map.of(), null, List.of(), false),
                handoff,
                false,
                false,
                outcome,
                Reviews.NONE);
    }

    /** AI 不可用：系统消息 + 转人工或留言。没有认领成功时（开关、轮数）只核对会话状态。 */
    private void unavailable(Claim claim, String cause, boolean blockToday) {
        tx.executeWithoutResult(s -> sessions.lock(claim.sessionId())
                .filter(r -> waiting(r) && r.lastBuyerSeq == claim.seq())
                .filter(r -> r.aiClaimSeq != claim.seq() || r.aiClaimTry <= claim.tryNo())
                .ifPresent(r -> {
                    if (blockToday) {
                        r.aiBlockedUntil = time.now().toLocalDate().plusDays(1).atStartOfDay();
                        sessions.blockAi(r.id, r.aiBlockedUntil);
                    }
                    fail(r, cause);
                }));
        count("unavailable");
        log.info("chat ai unavailable, session={} cause={}", claim.sessionId(), cause);
    }

    private void fail(ChatSessionRow r, String cause) {
        writer.event(r, "AI", cause, Actor.SYSTEM);
        writer.route(r, Event.AI_FAILED, null, Actor.SYSTEM);
        writer.save(r);
    }

    // ---------------------------------------------------------------- 扫描

    /** 已持有行锁：该答而没人在答的（触发丢了、实例退出）。答不了或试够了按不可用处理，否则重新触发。返回是否有变化（由调用方写回）。 */
    boolean settleStuck(ChatSessionRow r) {
        LocalDateTime now = time.now();
        if (!waiting(r) || (r.aiClaimSeq == r.lastBuyerSeq && r.aiClaimUntil != null && r.aiClaimUntil.isAfter(now))) {
            return false;
        }
        boolean exhausted = r.aiClaimSeq == r.lastBuyerSeq && r.aiClaimTry >= MAX_TRIES;
        if (exhausted || !writer.aiUsable(r, now)) {
            writer.event(r, "AI", exhausted ? "STUCK" : "OFF", Actor.SYSTEM);
            writer.route(r, Event.AI_FAILED, null, Actor.SYSTEM);
            return true;
        }
        due(r.id, r.lastBuyerSeq);
        return false;
    }

    private void count(String outcome) {
        meters.counter("shop.chat.ai.rounds", "outcome", outcome).increment();
    }
}
