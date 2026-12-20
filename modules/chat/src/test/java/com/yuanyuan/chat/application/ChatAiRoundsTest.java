package com.yuanyuan.chat.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import org.junit.jupiter.api.Test;

/** AI 接待触发按会话去重（review 2026-12-19 R-04）：同会话只有一条线程在等安静期，新序号不丢。 */
class ChatAiRoundsTest {

    private final AtomicInteger started = new AtomicInteger();
    private final List<Thread> threads = new CopyOnWriteArrayList<>();
    private final List<Throwable> errors = new CopyOnWriteArrayList<>();
    private final List<Integer> waited = new CopyOnWriteArrayList<>();
    private final List<Integer> answered = new CopyOnWriteArrayList<>();

    private final BiConsumer<Long, Runnable> starter = (id, body) -> {
        started.incrementAndGet();
        threads.add(Thread.ofVirtual().name("test-round-" + id).start(body));
    };

    /** 等的阶段停在闩上，模拟安静期。 */
    private final CountDownLatch waiting = new CountDownLatch(1);

    private final CountDownLatch quiet = new CountDownLatch(1);

    private String gated(long id, int seq) throws InterruptedException {
        waited.add(seq);
        waiting.countDown();
        assertThat(quiet.await(10, TimeUnit.SECONDS)).isTrue();
        return "row-" + seq;
    }

    private ChatAiRounds<String> rounds(ChatAiRounds.Wait<String> wait, ChatAiRounds.Answer<String> answer) {
        return new ChatAiRounds<>(wait, answer, starter, (id, e) -> errors.add(e));
    }

    private void joinAll() throws InterruptedException {
        for (Thread t : threads) {
            assertThat(t.join(Duration.ofSeconds(10))).isTrue();
        }
    }

    @Test
    void burstOnOneSessionStartsOneThreadAndAnswersOnlyTheLatestSeq() throws Exception {
        ChatAiRounds<String> rounds = rounds(this::gated, (id, seq, row) -> {
            assertThat(row).isEqualTo("row-" + seq);
            answered.add(seq);
        });

        rounds.trigger(7L, 1);
        assertThat(waiting.await(10, TimeUnit.SECONDS)).isTrue();
        for (int seq = 2; seq <= 20; seq++) {
            rounds.trigger(7L, seq);
        }
        assertThat(started).hasValue(1);
        assertThat(rounds.waiting()).isEqualTo(1);

        quiet.countDown();
        joinAll();
        // 期间来的 19 条合成一轮：按最新序号重新等，只答它
        assertThat(waited).containsExactly(1, 20);
        assertThat(answered).containsExactly(20);
        assertThat(started).hasValue(1);
        assertThat(rounds.waiting()).isZero();
        assertThat(errors).isEmpty();
    }

    @Test
    void sessionsDoNotShareAThread() throws Exception {
        List<String> ran = new CopyOnWriteArrayList<>();
        ChatAiRounds<String> rounds = rounds((id, seq) -> "r", (id, seq, row) -> ran.add(id + ":" + seq));

        rounds.trigger(1L, 3);
        rounds.trigger(2L, 5);
        joinAll();

        assertThat(started).hasValue(2);
        assertThat(ran).containsExactlyInAnyOrder("1:3", "2:5");
        assertThat(rounds.waiting()).isZero();
    }

    @Test
    void nothingToAnswerWhenTheWaitSaysSo() throws Exception {
        ChatAiRounds<String> rounds = rounds((id, seq) -> null, (id, seq, row) -> answered.add(seq));

        rounds.trigger(7L, 1);
        joinAll();

        assertThat(answered).isEmpty();
        assertThat(rounds.waiting()).isZero();
    }

    /** 回答（调模型）期间买家又发消息：不排在旧一轮后面，另起线程去等。 */
    @Test
    void triggerWhileAnsweringStartsANewWaiter() throws Exception {
        CountDownLatch answering = new CountDownLatch(1);
        CountDownLatch model = new CountDownLatch(1);
        ChatAiRounds<String> rounds = rounds(
                (id, seq) -> {
                    waited.add(seq);
                    return "r";
                },
                (id, seq, row) -> {
                    answered.add(seq);
                    if (seq == 1) {
                        answering.countDown();
                        try {
                            assertThat(model.await(10, TimeUnit.SECONDS)).isTrue();
                        } catch (InterruptedException e) {
                            throw new IllegalStateException(e);
                        }
                    }
                });

        rounds.trigger(7L, 1);
        assertThat(answering.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(rounds.waiting()).isZero();
        rounds.trigger(7L, 2);
        // 第二轮不等第一轮的模型调用
        assertThat(threads.get(1).join(Duration.ofSeconds(10))).isTrue();
        assertThat(answered).containsExactly(1, 2);

        model.countDown();
        joinAll();
        assertThat(started).hasValue(2);
        assertThat(errors).isEmpty();
    }

    /** 同一序号在等的期间再次触发（认领到期后重排）：并进在等的这一轮，不多答一次。 */
    @Test
    void sameSeqTriggeredAgainWhileWaitingIsAnsweredOnce() throws Exception {
        ChatAiRounds<String> rounds = rounds(this::gated, (id, seq, row) -> answered.add(seq));

        rounds.trigger(7L, 4);
        assertThat(waiting.await(10, TimeUnit.SECONDS)).isTrue();
        rounds.trigger(7L, 4);
        quiet.countDown();
        joinAll();

        assertThat(started).hasValue(1);
        assertThat(answered).containsExactly(4);
        assertThat(rounds.waiting()).isZero();
    }

    /** 较早的序号晚到不会把要答的序号往回改。 */
    @Test
    void olderSeqArrivingLateDoesNotReplaceTheLatest() throws Exception {
        ChatAiRounds<String> rounds = rounds(this::gated, (id, seq, row) -> answered.add(seq));

        rounds.trigger(7L, 9);
        assertThat(waiting.await(10, TimeUnit.SECONDS)).isTrue();
        rounds.trigger(7L, 8);
        quiet.countDown();
        joinAll();

        assertThat(answered).containsExactly(9);
    }

    @Test
    void failedWaitIsReportedAndDoesNotLoseASeqThatArrivedMeanwhile() throws Exception {
        CountDownLatch failing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ChatAiRounds<String> rounds = rounds(
                (id, seq) -> {
                    waited.add(seq);
                    if (seq == 1) {
                        failing.countDown();
                        assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
                        throw new IllegalStateException("boom");
                    }
                    return "r";
                },
                (id, seq, row) -> answered.add(seq));

        rounds.trigger(7L, 1);
        assertThat(failing.await(10, TimeUnit.SECONDS)).isTrue();
        rounds.trigger(7L, 2);
        release.countDown();
        joinAll();

        assertThat(waited).containsExactly(1, 2);
        assertThat(answered).containsExactly(2);
        assertThat(errors).hasSize(1);
        assertThat(rounds.waiting()).isZero();
    }

    @Test
    void failedWaitOrAnswerLeavesTheSessionFreeForLaterTriggers() throws Exception {
        ChatAiRounds<String> rounds = rounds(
                (id, seq) -> {
                    if (seq == 1) {
                        throw new IllegalStateException("wait");
                    }
                    return "r";
                },
                (id, seq, row) -> {
                    answered.add(seq);
                    if (seq == 2) {
                        throw new IllegalStateException("answer");
                    }
                });

        rounds.trigger(7L, 1);
        joinAll();
        assertThat(rounds.waiting()).isZero();
        rounds.trigger(7L, 2);
        joinAll();
        assertThat(rounds.waiting()).isZero();
        rounds.trigger(7L, 3);
        joinAll();

        assertThat(started).hasValue(3);
        assertThat(answered).containsExactly(2, 3);
        assertThat(errors).hasSize(2);
    }

    @Test
    void interruptedWaitClearsTheSessionSoLaterTriggersStartAgain() throws Exception {
        CountDownLatch sleeping = new CountDownLatch(1);
        ChatAiRounds<String> rounds = rounds(
                (id, seq) -> {
                    if (seq == 1) {
                        sleeping.countDown();
                        Thread.sleep(60_000);
                    }
                    return "r";
                },
                (id, seq, row) -> answered.add(seq));

        rounds.trigger(7L, 1);
        assertThat(sleeping.await(10, TimeUnit.SECONDS)).isTrue();
        threads.get(0).interrupt();
        joinAll();
        assertThat(rounds.waiting()).isZero();

        rounds.trigger(7L, 2);
        joinAll();
        assertThat(started).hasValue(2);
        assertThat(answered).containsExactly(2);
        assertThat(errors).isEmpty();
    }

    @Test
    void starterFailureDoesNotLeaveTheSessionMarkedAsWaiting() {
        ChatAiRounds<String> rounds = new ChatAiRounds<>(
                (id, seq) -> "r",
                (id, seq, row) -> {},
                (id, body) -> {
                    throw new IllegalStateException("no thread");
                },
                (id, e) -> errors.add(e));

        assertThatThrownBy(() -> rounds.trigger(7L, 1)).isInstanceOf(IllegalStateException.class);
        assertThat(rounds.waiting()).isZero();
    }
}
