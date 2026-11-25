package com.yuanyuan.chat.application;

import com.yuanyuan.agent.api.AiCallResult;
import com.yuanyuan.agent.api.AiOutcome;
import com.yuanyuan.chat.application.ChatAiBreaker.Use;
import com.yuanyuan.chat.application.ChatAiCalls.AiFailed;
import com.yuanyuan.chat.application.ChatAiCalls.Deadline;
import com.yuanyuan.chat.application.ChatAiCalls.Failure;
import com.yuanyuan.chat.application.ChatAiCalls.Lane;
import com.yuanyuan.chat.application.ChatAiCalls.Purpose;
import com.yuanyuan.chat.domain.ChatPiiScrubber;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.Locale;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * AI 回答发给买家之前的第二层检查：模型复核（技能 b2b-chat-review，LIGHT，设计 22-B2B 贸易站 §7.3，b2b-#35）。代码规则看不懂的语义承诺由它管。
 * <b>必经，没有开关</b>：判定任一为真、超时、出错、拒答、输出不合法、预算用完、熔断打开，一律按没过。
 */
@Component
class ChatReviewer {

    private static final Logger log = LoggerFactory.getLogger(ChatReviewer.class);

    static final Duration TIMEOUT = Duration.ofSeconds(8);

    private final ChatAiCalls calls;
    private final ChatAiBreaker breaker;
    private final MeterRegistry meters;

    ChatReviewer(ChatAiCalls calls, ChatAiBreaker breaker, MeterRegistry meters) {
        this.calls = calls;
        this.breaker = breaker;
        this.meters = meters;
    }

    /**
     * @param verdict 没有拿到判定时为空
     * @param retry 换一稿再试有没有用（开关、预算、熔断拦下的没用）
     */
    record Review(Optional<ChatReviewVerdict> verdict, boolean retry) {

        boolean passed() {
            return verdict.map(ChatReviewVerdict::passed).orElse(false);
        }

        boolean onlyCommercial() {
            return verdict.map(ChatReviewVerdict::onlyCommercial).orElse(false);
        }
    }

    /**
     * @param answer 最终要发的文字（译成其他语言之前的英文）
     * @param message 买家这一轮的话（已脱敏、已转义）
     */
    Review review(ChatCatalogPrompt kb, String answer, String message, Deadline round) {
        Review r;
        try {
            r = call(kb, answer, message, round);
        } catch (RuntimeException | StackOverflowError e) {
            log.error("chat review failed: {}", e.getClass().getName());
            r = none("error", true);
        }
        if (r.verdict().isPresent()) {
            if (r.passed()) {
                count("passed");
            }
            r.verdict().get().flags().forEach(f -> count(f.name().toLowerCase(Locale.ROOT)));
        }
        return r;
    }

    private Review call(ChatCatalogPrompt kb, String answer, String message, Deadline round) {
        if (breaker.open(Use.REVIEW)) {
            return none("breaker", false);
        }
        // 回答里可能有知识库公开的邮箱，网关不认公开邮箱：换成占位符再送
        String text = ChatPrompts.escape(new ChatPiiScrubber().scrub(answer));
        AiCallResult result;
        try {
            result = calls.call(
                    Purpose.REVIEW,
                    Lane.REPLY,
                    ChatPrompts.review(kb.catalog(), kb.kb(), message, text),
                    round.atMost(TIMEOUT));
        } catch (AiFailed e) {
            Failure f = e.failure();
            if (!e.queued() && (f == Failure.TIMEOUT || f == Failure.UNAVAILABLE)) {
                breaker.failure(Use.REVIEW, f.name());
            }
            log.info("chat review not available: {}", f);
            return none(
                    e.queued() ? "queue" : f.name().toLowerCase(Locale.ROOT),
                    f != Failure.DISABLED && f != Failure.BUDGET);
        }
        Optional<ChatReviewVerdict> verdict = result.ok() ? ChatReviewVerdict.parse(result.text()) : Optional.empty();
        if (verdict.isPresent()) {
            breaker.success(Use.REVIEW);
            return new Review(verdict, true);
        }
        if (result.outcome() == AiOutcome.REFUSED) {
            log.info("chat review refused, call={}", result.callId());
            return none("refused", true);
        }
        breaker.failure(Use.REVIEW, AiOutcome.INVALID_OUTPUT.name());
        log.info("chat review unusable: {} call={}", result.outcome(), result.callId());
        return none("invalid_output", true);
    }

    private Review none(String result, boolean retry) {
        count(result);
        return new Review(Optional.empty(), retry);
    }

    private void count(String result) {
        meters.counter("shop.chat.ai.review", "result", result).increment();
    }
}
