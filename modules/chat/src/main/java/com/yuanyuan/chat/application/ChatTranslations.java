package com.yuanyuan.chat.application;

import com.yuanyuan.chat.api.ChatError;
import com.yuanyuan.chat.api.ChatMessageView;
import com.yuanyuan.chat.api.ChatSender;
import com.yuanyuan.chat.api.ChatSessionStatus;
import com.yuanyuan.chat.api.ChatTranslationApi;
import com.yuanyuan.chat.application.ChatAiCalls.Deadline;
import com.yuanyuan.chat.application.ChatAiCalls.Lane;
import com.yuanyuan.chat.domain.ChatLanguages;
import com.yuanyuan.chat.infrastructure.ChatMessageRepository;
import com.yuanyuan.chat.infrastructure.ChatMessageRepository.MessageRow;
import com.yuanyuan.chat.infrastructure.ChatSessionRepository;
import com.yuanyuan.chat.infrastructure.ChatSessionRow;
import com.yuanyuan.common.BizException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 消息翻译（设计 22-B2B 贸易站 §7.6），只受 {@code chat.translate} 控制。给坐席的中文：打开、接起、接管时补译最近若干条，人工会话里
 * 买家消息逐条异步补，补上后坐席连接按 {@code translation_rev} 重推那一条。给买家的：坐席消息先译后落库（下行只推新序号，晚到的译文买家
 * 看不到），译不成不带译文落库并标注。
 */
@Service
class ChatTranslations implements ChatTranslationApi {

    private static final Logger log = LoggerFactory.getLogger(ChatTranslations.class);

    /** 补译一批的总时限：接口同步等它。 */
    private static final Duration BATCH_TIMEOUT = Duration.ofSeconds(25);

    private static final int BATCH_PARALLEL = 4;
    private static final String STAFF_LANGUAGE = "zh";

    private final ChatSessionRepository sessions;
    private final ChatMessageRepository messages;
    private final ChatTranslator translator;
    private final ChatSettings settings;
    private final ChatSecrets secrets;
    private final ChatViews views;
    private final ChatChanges changes;
    private final TransactionTemplate tx;

    /** 正在补译的会话；值为 true 表示期间又有新消息，做完再来一轮。 */
    private final Map<Long, Boolean> running = new HashMap<>();

    ChatTranslations(
            ChatSessionRepository sessions,
            ChatMessageRepository messages,
            ChatTranslator translator,
            ChatSettings settings,
            ChatSecrets secrets,
            ChatViews views,
            ChatChanges changes,
            PlatformTransactionManager txManager) {
        this.sessions = sessions;
        this.messages = messages;
        this.translator = translator;
        this.settings = settings;
        this.secrets = secrets;
        this.views = views;
        this.changes = changes;
        this.tx = new TransactionTemplate(txManager);
    }

    // ---------------------------------------------------------------- 给坐席

    @Override
    public List<ChatMessageView> translateRecent(long sessionId) {
        ChatSessionRow r = find(sessionId);
        if (settings.translateOn()) {
            fill(r.id, true);
        }
        return views.staffMessages(messages.recent(sessionId, settings.translateRecent()));
    }

    /** 提交后异步补译；关着不做。 */
    void dueAfterCommit(long sessionId) {
        if (!settings.translateOn()) {
            return;
        }
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            start(sessionId);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                start(sessionId);
            }
        });
    }

    private void start(long sessionId) {
        synchronized (running) {
            if (running.containsKey(sessionId)) {
                running.put(sessionId, true);
                return;
            }
            running.put(sessionId, false);
        }
        Thread.ofVirtual().name("chat-translate-" + sessionId).start(() -> {
            boolean again = true;
            while (again) {
                try {
                    fill(sessionId, false);
                } catch (RuntimeException e) {
                    log.warn(
                            "chat translation failed, session={} cause={}",
                            sessionId,
                            e.getClass().getSimpleName());
                }
                synchronized (running) {
                    again = Boolean.TRUE.equals(running.get(sessionId));
                    if (again) {
                        running.put(sessionId, false);
                    } else {
                        running.remove(sessionId);
                    }
                }
            }
        });
    }

    /** 补译缺中文的买家与 AI 消息；retryFailed 时上次失败的也再试。 */
    private void fill(long sessionId, boolean retryFailed) {
        List<MessageRow> todo = messages.recent(sessionId, settings.translateRecent()).stream()
                .filter(m ->
                        Set.of(ChatSender.BUYER.name(), ChatSender.AI.name()).contains(m.sender()))
                .filter(m -> m.translationsCipher() == null && (retryFailed || !m.translationFailed()))
                .toList();
        Deadline batch = Deadline.in(BATCH_TIMEOUT);
        Semaphore parallel = new Semaphore(BATCH_PARALLEL);
        List<Thread> threads = new ArrayList<>();
        // 新的先译：坐席先看最近的
        for (MessageRow m : todo.reversed()) {
            String text = source(m);
            if (!needed(text, STAFF_LANGUAGE)) {
                continue;
            }
            parallel.acquireUninterruptibly();
            if (batch.left() <= 0) {
                break;
            }
            threads.add(Thread.ofVirtual().start(() -> {
                try {
                    save(m, translator.translate(text, STAFF_LANGUAGE, Lane.BACKGROUND, sooner(batch)));
                } catch (RuntimeException e) {
                    log.warn(
                            "chat translation failed, message={} cause={}",
                            m.id(),
                            e.getClass().getSimpleName());
                } finally {
                    parallel.release();
                }
            }));
        }
        for (Thread t : threads) {
            try {
                t.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private Deadline sooner(Deadline batch) {
        Deadline one = Deadline.in(settings.translateTimeout());
        return one.left() < batch.left() ? one : batch;
    }

    /** AI 以其他语言回答的，按英文原文译更准。 */
    private String source(MessageRow m) {
        String original = secrets.decrypt(m.originalCipher());
        return original == null ? secrets.decrypt(m.textCipher()) : original;
    }

    private void save(MessageRow m, Optional<String> zh) {
        tx.executeWithoutResult(s -> sessions.lock(m.sessionId())
                .filter(r -> r.anonymizedAt == null)
                .ifPresent(r -> {
                    byte[] cipher = zh.map(
                                    t -> secrets.encrypt(ChatViews.JSON.writeValueAsString(Map.of(STAFF_LANGUAGE, t))))
                            .orElse(null);
                    if (messages.saveTranslation(m.id(), cipher, r.translationRev + 1)) {
                        sessions.nextTranslationRev(r);
                        changes.changed(r.id);
                    }
                }));
    }

    // ---------------------------------------------------------------- 给买家

    @Override
    public Preview preview(long sessionId, long agentId, String text) {
        ChatSessionRow r = find(sessionId);
        if (!ChatSessionStatus.HUMAN_ACTIVE.name().equals(r.status) || r.agentId == null || r.agentId != agentId) {
            throw new BizException(ChatError.CHAT_CONFLICT);
        }
        String body = ChatTexts.text(text);
        if (!settings.translateOn()) {
            return new Preview(PreviewStatus.DISABLED, r.language, null);
        }
        if (!needed(body, r.language)) {
            return new Preview(PreviewStatus.NOT_NEEDED, r.language, null);
        }
        return forBuyer(body, r.language)
                .map(t -> new Preview(PreviewStatus.OK, r.language, t))
                .orElseGet(() -> new Preview(PreviewStatus.FAILED, r.language, null));
    }

    /** 坐席的话要不要译给买家。 */
    boolean neededForBuyer(String text, String language) {
        return settings.translateOn() && needed(text, language);
    }

    Optional<String> forBuyer(String text, String language) {
        return translator.translate(text, language, Lane.REPLY, Deadline.in(settings.translateTimeout()));
    }

    private static boolean needed(String text, String language) {
        return text != null
                && ChatLanguages.hasLetters(text)
                && !ChatLanguages.detect(text, language).equals(language);
    }

    private ChatSessionRow find(long sessionId) {
        return sessions.find(sessionId)
                .filter(r -> r.anonymizedAt == null)
                .orElseThrow(() -> new BizException(ChatError.CHAT_NOT_FOUND));
    }
}
