package com.yuanyuan.chat.application;

import com.yuanyuan.agent.api.AgentError;
import com.yuanyuan.agent.api.AiCallCommand;
import com.yuanyuan.agent.api.AiCallResult;
import com.yuanyuan.agent.api.AiCompletionApi;
import com.yuanyuan.chat.domain.ChatIdentity;
import com.yuanyuan.common.BizException;
import com.yuanyuan.spi.BizContext;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 聊天调用 AI 网关：虚拟线程里调，外层限时。超时不打断正在进行的请求（打断会让网关写不了审计、记不了花费），只是不再要它的结果；
 * 占着的名额到它真正结束才还，所以并发有上限。回答与翻译 / 总结各有名额，补译再多也不挤占回答。
 */
@Component
class ChatAiCalls {

    static final String ROLE = "b2b-chat";
    static final BizContext BIZ = BizContext.of(ChatIdentity.CODE);

    private static final Logger log = LoggerFactory.getLogger(ChatAiCalls.class);
    private static final int REPLY_SLOTS = 16;
    private static final int BACKGROUND_SLOTS = 8;

    private final AiCompletionApi ai;
    private final ChatSettings settings;
    private final Semaphore replies = new Semaphore(REPLY_SLOTS);
    private final Semaphore background = new Semaphore(BACKGROUND_SLOTS);

    ChatAiCalls(AiCompletionApi ai, ChatSettings settings) {
        this.ai = ai;
        this.settings = settings;
    }

    enum Lane {
        REPLY,
        BACKGROUND
    }

    /** 为什么调：真正调用前按它复查开关（等名额、等前一次调用期间可能刚关）。 */
    enum Purpose {
        REPLY,
        /** 回答发出前的复核：与回答同一组名额、同一组开关，没有单独的开关。 */
        REVIEW,
        SUMMARY,
        TRANSLATE
    }

    enum Failure {
        /** 超过时限，或没排到名额。 */
        TIMEOUT,
        /** 服务商出错。 */
        UNAVAILABLE,
        /** chat.ai / chat.translate / agent.ai 关着，或 agent.suggest-only 开着。 */
        DISABLED,
        BUDGET,
        /** 网关在输入里查到个人信息，没有调用模型。 */
        PII
    }

    /** 调用没有得到结果；消息只有类别。 */
    static final class AiFailed extends Exception {

        private static final long serialVersionUID = 1L;

        private final transient Failure failure;
        private final boolean queued;

        AiFailed(Failure failure) {
            this(failure, false);
        }

        private AiFailed(Failure failure, boolean queued) {
            super(failure.name(), null, false, false);
            this.failure = failure;
            this.queued = queued;
        }

        /** 没排到名额就到时限了（或开始时就已到时限）：模型没有被调用，不算它的故障（不计熔断）。 */
        boolean queued() {
            return queued;
        }

        Failure failure() {
            return failure;
        }
    }

    /** 时限。 */
    record Deadline(long nanos) {

        static Deadline in(Duration d) {
            return new Deadline(System.nanoTime() + d.toNanos());
        }

        /** 不晚于 d 之后的时限。 */
        Deadline atMost(Duration d) {
            Deadline other = in(d);
            return other.left() < left() ? other : this;
        }

        long left() {
            return nanos - System.nanoTime();
        }
    }

    AiCallResult call(Purpose purpose, Lane lane, AiCallCommand cmd, Deadline deadline) throws AiFailed {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("AI must not be called inside a transaction");
        }
        if (deadline.left() <= 0) {
            throw new AiFailed(Failure.TIMEOUT, true);
        }
        Semaphore slots = lane == Lane.REPLY ? replies : background;
        try {
            if (!slots.tryAcquire(Math.max(0, deadline.left()), TimeUnit.NANOSECONDS)) {
                throw new AiFailed(Failure.TIMEOUT, true);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AiFailed(Failure.TIMEOUT);
        }
        if (deadline.left() <= 0) {
            slots.release();
            throw new AiFailed(Failure.TIMEOUT, true);
        }
        if (!(purpose == Purpose.TRANSLATE ? settings.translateOn() : settings.aiOn())) {
            slots.release();
            throw new AiFailed(Failure.DISABLED);
        }
        CompletableFuture<AiCallResult> result = new CompletableFuture<>();
        Thread.ofVirtual().name("chat-ai").start(() -> {
            try {
                result.complete(ai.complete(cmd));
            } catch (Throwable e) {
                result.completeExceptionally(e);
            } finally {
                slots.release();
            }
        });
        try {
            return result.get(Math.max(1, deadline.left()), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            throw new AiFailed(Failure.TIMEOUT);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AiFailed(Failure.TIMEOUT);
        } catch (ExecutionException e) {
            throw new AiFailed(classify(cmd, e.getCause()));
        }
    }

    private static Failure classify(AiCallCommand cmd, Throwable e) {
        if (e instanceof BizException b) {
            if (b.code().equals(AgentError.AGT_AI_DISABLED.code())) {
                return Failure.DISABLED;
            }
            if (b.code().equals(AgentError.AGT_AI_BUDGET_EXHAUSTED.code())) {
                return Failure.BUDGET;
            }
            if (b.code().equals(AgentError.AGT_PII_IN_PROMPT.code())) {
                return Failure.PII;
            }
            log.warn("chat ai call {} failed: {}", cmd.skill(), b.code());
            return Failure.UNAVAILABLE;
        }
        // 只记类型：异常消息里可能带输入
        log.error("chat ai call {} failed: {}", cmd.skill(), e.getClass().getName());
        return Failure.UNAVAILABLE;
    }
}
