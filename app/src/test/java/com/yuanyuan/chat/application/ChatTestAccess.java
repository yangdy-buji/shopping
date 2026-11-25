package com.yuanyuan.chat.application;

import com.yuanyuan.chat.api.ChatKnowledgeSource.Knowledge;
import com.yuanyuan.chat.api.ChatSender;
import com.yuanyuan.chat.application.ChatAiCalls.Deadline;
import com.yuanyuan.chat.application.ChatAiCalls.Lane;
import com.yuanyuan.chat.application.ChatWriter.Actor;
import com.yuanyuan.chat.application.ChatWriter.Extras;
import com.yuanyuan.chat.domain.ChatAiAvailability;
import com.yuanyuan.chat.domain.ChatPiiScrubber;
import com.yuanyuan.chat.domain.ChatRoutingPolicy.Event;
import com.yuanyuan.chat.infrastructure.ChatMessageRepository;
import com.yuanyuan.chat.infrastructure.ChatMessageRepository.MessageRow;
import com.yuanyuan.chat.infrastructure.ChatSessionRepository;
import com.yuanyuan.chat.infrastructure.ChatSessionRow;
import com.yuanyuan.common.id.IdGenerator;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 集成测试用：推进 worker 任务的一轮、看与清聊天 AI 的熔断、摆会话数据。 */
public final class ChatTestAccess {

    private ChatTestAccess() {}

    public static void route(ApplicationContext ctx) {
        ctx.getBean(ChatRoute.class).runOnce();
    }

    public static void summaries(ApplicationContext ctx) {
        ctx.getBean(ChatSummarizer.class).runOnce();
    }

    public static void closeBreaker(ApplicationContext ctx) {
        for (ChatAiBreaker.Use u : ChatAiBreaker.Use.values()) {
            ctx.getBean(ChatAiBreaker.class).success(u);
        }
    }

    public static void openBreaker(ApplicationContext ctx) {
        for (int i = 0; i < ChatAiBreaker.THRESHOLD; i++) {
            ctx.getBean(ChatAiBreaker.class).failure(ChatAiBreaker.Use.REPLY, "TEST");
        }
    }

    public static boolean aiAvailable(ApplicationContext ctx) {
        return ctx.getBean(ChatAiAvailability.class).available();
    }

    /** 看护的一轮；每次新建，不受上次限频影响。返回的对象再跑即受限频。 */
    public static Runnable watch(ApplicationContext ctx, Clock clock) {
        ChatWatch w = new ChatWatch(
                ctx.getBean(ChatSessionRepository.class),
                ctx.getBean(ChatSettings.class),
                ctx.getBean(com.yuanyuan.agent.api.AiUsageApi.class),
                new ChatTime(clock),
                clock);
        return w::runOnce;
    }

    /** 一句话。 */
    public record Said(ChatSender sender, String text) {}

    /**
     * 摆好会话里已有的话（首句须是买家的），不经 AI。close 为真时随即由买家关闭（登记总结）；否则末句须不是买家的，不触发回答。
     * 返回最后一条的序号。
     */
    public static int seed(ApplicationContext ctx, long sessionId, List<Said> said, boolean close) {
        ChatWriter writer = ctx.getBean(ChatWriter.class);
        return tx(ctx).execute(s -> {
            ChatSessionRow r = writer.lock(sessionId);
            boolean routed = false;
            for (Said x : said) {
                writer.append(
                        r,
                        x.sender(),
                        x.sender() == ChatSender.AGENT ? Long.valueOf(1) : null,
                        x.sender() == ChatSender.AI ? null : UUID.randomUUID().toString(),
                        x.text(),
                        Extras.NONE);
                if (!routed) {
                    writer.route(r, Event.BUYER_MESSAGE, null, Actor.BUYER);
                    routed = true;
                }
            }
            if (close) {
                writer.route(r, Event.BUYER_CLOSE, null, Actor.BUYER);
            }
            writer.save(r);
            return r.lastSeq;
        });
    }

    /** 复核一段回答：判定为真的字段；没拿到判定为空。知识按评测样例给。 */
    public static Optional<Set<String>> review(
            ApplicationContext ctx, Knowledge knowledge, String answer, String buyerMessage) {
        return ctx.getBean(ChatReviewer.class)
                .review(
                        new ChatCatalogPrompt(knowledge),
                        answer,
                        ChatPrompts.escape(new ChatPiiScrubber().scrub(buyerMessage)),
                        Deadline.in(Duration.ofSeconds(20)))
                .verdict()
                .map(v -> v.flags().stream().map(ChatReviewVerdict.Flag::field).collect(Collectors.toSet()));
    }

    public static Optional<String> translate(ApplicationContext ctx, String text, String target) {
        return ctx.getBean(ChatTranslator.class)
                .translate(text, target, Lane.BACKGROUND, Deadline.in(Duration.ofSeconds(30)));
    }

    /** 给一条消息补上中文译文，同翻译写回的做法（坐席连接会重推）。 */
    public static void translated(ApplicationContext ctx, long sessionId, int seq, String zh) {
        ChatSessionRepository sessions = ctx.getBean(ChatSessionRepository.class);
        ChatMessageRepository messages = ctx.getBean(ChatMessageRepository.class);
        tx(ctx).executeWithoutResult(s -> {
            ChatSessionRow r = sessions.lock(sessionId).orElseThrow();
            MessageRow m = messages.after(sessionId, seq - 1, 1).getFirst();
            byte[] cipher = ctx.getBean(ChatSecrets.class).encrypt(ChatViews.JSON.writeValueAsString(Map.of("zh", zh)));
            if (messages.saveTranslation(m.id(), cipher, r.translationRev + 1)) {
                sessions.nextTranslationRev(r);
                ctx.getBean(ChatChanges.class).changed(r.id);
            }
        });
    }

    /** 写一版总结并发事件（商机时间线由监听写）。 */
    public static void summary(ApplicationContext ctx, long sessionId, int version, int uptoSeq, String json) {
        ChatSessionRepository sessions = ctx.getBean(ChatSessionRepository.class);
        tx(ctx).executeWithoutResult(s -> {
            ChatSessionRow r = sessions.lock(sessionId).orElseThrow();
            ctx.getBean(ChatMessageRepository.class)
                    .insertSummary(
                            ctx.getBean(IdGenerator.class).nextId(),
                            sessionId,
                            version,
                            uptoSeq,
                            ctx.getBean(ChatSecrets.class).encrypt(json),
                            ctx.getBean(ChatTime.class).now());
            ctx.getBean(ChatWriter.class).summaryReady(r, version, uptoSeq);
        });
    }

    private static TransactionTemplate tx(ApplicationContext ctx) {
        return new TransactionTemplate(ctx.getBean(PlatformTransactionManager.class));
    }
}
