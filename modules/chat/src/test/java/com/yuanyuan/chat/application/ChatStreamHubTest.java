package com.yuanyuan.chat.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.chat.api.ChatMessageView;
import com.yuanyuan.chat.api.ChatSender;
import com.yuanyuan.chat.api.ChatStreamListener;
import com.yuanyuan.chat.api.ChatStreamSubscription;
import com.yuanyuan.chat.application.ChatStreamHub.Frame;
import com.yuanyuan.chat.application.ChatStreamHub.Lane;
import com.yuanyuan.chat.application.ChatStreamHub.Limits;
import com.yuanyuan.chat.application.ChatStreamHub.Source;
import com.yuanyuan.common.BizException;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** 下行连接：补齐、唤醒、心跳、到时结束、上限与释放（不连库）。 */
class ChatStreamHubTest {

    static final Duration LONG = Duration.ofMinutes(5);

    ChatStreamHub hub;

    /** 内存里的会话：消息按 seq 追加，可注入读失败。 */
    static class Store implements Source<String> {
        final List<ChatMessageView> messages = new CopyOnWriteArrayList<>();
        final List<Integer> seen = new CopyOnWriteArrayList<>();
        final AtomicInteger failNext = new AtomicInteger();
        volatile String state = "NEW";
        volatile boolean gone;
        volatile boolean allowed = true;
        final AtomicInteger reads = new AtomicInteger();
        final AtomicInteger inFlight = new AtomicInteger();
        final AtomicInteger maxInFlight = new AtomicInteger();
        volatile long readMillis;

        void add(int seq) {
            messages.add(new ChatMessageView(
                    seq, ChatSender.BUYER, null, "m" + seq, "en", null, null, null, Instant.now(), null, null));
        }

        @Override
        public Optional<Frame<String>> read(int after) {
            reads.incrementAndGet();
            maxInFlight.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
            try {
                if (readMillis > 0) {
                    Thread.sleep(readMillis);
                }
                return doRead(after);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            } finally {
                inFlight.decrementAndGet();
            }
        }

        @Override
        public boolean allowed() {
            return allowed;
        }

        private Optional<Frame<String>> doRead(int after) {
            if (failNext.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
                throw new IllegalStateException("database down");
            }
            if (gone) {
                return Optional.empty();
            }
            List<ChatMessageView> all =
                    messages.stream().filter(m -> m.seq() > after).toList();
            List<ChatMessageView> page = all.size() > 2 ? all.subList(0, 2) : all;
            return Optional.of(new Frame<>(state, page, all.size() > 2));
        }

        @Override
        public boolean sameState(String before, String now) {
            return before.equals(now);
        }

        @Override
        public void seen(int seq) {
            seen.add(seq);
        }
    }

    static class Sink implements ChatStreamListener<String> {
        final LinkedBlockingQueue<String> events = new LinkedBlockingQueue<>();
        volatile boolean broken;
        volatile boolean allowed = true;
        volatile RuntimeException bug;

        @Override
        public boolean allowed() {
            return allowed;
        }

        @Override
        public void onMessage(ChatMessageView m) throws IOException {
            write("m" + m.seq());
        }

        @Override
        public void onSession(String s) throws IOException {
            write("s:" + s);
        }

        @Override
        public void onPing() throws IOException {
            write("ping");
        }

        @Override
        public void onEnd() {
            events.add("end");
        }

        private void write(String e) throws IOException {
            if (broken) {
                throw new IOException("client gone");
            }
            if (bug != null) {
                throw bug;
            }
            events.add(e);
        }

        String next() throws InterruptedException {
            return events.poll(10, TimeUnit.SECONDS);
        }

        List<String> next(int n) throws InterruptedException {
            List<String> out = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                out.add(next());
            }
            return out;
        }
    }

    ChatStreamHub hub(Duration poll, Duration ping, Duration life, int perViewer, int total) {
        return hub(new Limits(poll, ping, life, LONG, LONG, perViewer, 100, total, 2, 8));
    }

    ChatStreamHub hub(Limits limits) {
        hub = new ChatStreamHub(limits);
        hub.start();
        return hub;
    }

    ChatStreamSubscription open(long session, String viewer, int after, Store store, Sink sink) {
        return hub.open(session, Lane.BUYER, viewer, null, after, store, sink);
    }

    @AfterEach
    void stop() {
        if (hub != null) {
            hub.stop();
        }
    }

    void awaitSize(int n) {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (hub.size() != n && System.nanoTime() < until) {
            Thread.onSpinWait();
        }
        assertThat(hub.size()).isEqualTo(n);
    }

    @Test
    void sendsTheSessionThenEverythingAfterTheCursorInOrder() throws Exception {
        Store store = new Store();
        for (int i = 1; i <= 7; i++) {
            store.add(i);
        }
        Sink sink = new Sink();
        // 分页读完（每页 2 条），不重不漏
        hub(LONG, LONG, LONG, 5, 10);
        open(1, "v", 2, store, sink);
        assertThat(sink.next(6)).containsExactly("s:NEW", "m3", "m4", "m5", "m6", "m7");
    }

    @Test
    void aWakeDeliversAtOnceAndOnlyChangedStateIsSent() throws Exception {
        Store store = new Store();
        Sink sink = new Sink();
        hub(LONG, LONG, LONG, 5, 10);
        open(1, "v", 0, store, sink);
        assertThat(sink.next()).isEqualTo("s:NEW");
        store.add(1);
        hub.wake(1);
        assertThat(sink.next()).isEqualTo("m1");
        store.state = "HUMAN";
        store.add(2);
        hub.wake(2); // 别的会话的唤醒
        hub.wake(1);
        assertThat(sink.next(2)).containsExactly("s:HUMAN", "m2");
        assertThat(sink.events).isEmpty();
    }

    /** 补写的译文：已推过的重推一次，不动进度；还没推到的不重推；读失败不丢。 */
    @Test
    void aLaterTranslationIsPushedAgainWithoutMovingTheCursor() throws Exception {
        AtomicInteger rev = new AtomicInteger();
        AtomicInteger failUpdates = new AtomicInteger();
        List<String> asked = new CopyOnWriteArrayList<>();
        Store store = new Store() {
            @Override
            public Optional<Frame<String>> read(int after) {
                return super.read(after).map(f -> new Frame<>(f.session(), f.messages(), f.more(), rev.get()));
            }

            @Override
            public List<ChatMessageView> updated(int since, int uptoSeq) {
                if (failUpdates.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
                    throw new IllegalStateException("database down");
                }
                asked.add(since + "/" + uptoSeq);
                return messages.stream().filter(m -> m.seq() == 1).toList();
            }
        };
        store.add(1);
        store.add(2);
        Sink sink = new Sink() {
            @Override
            public void onUpdate(ChatMessageView m) {
                events.add("u" + m.seq());
            }
        };
        hub(Duration.ofMillis(50), LONG, LONG, 5, 10);
        open(1, "v", 0, store, sink);
        assertThat(sink.next(3)).containsExactly("s:NEW", "m1", "m2");
        failUpdates.set(1);
        rev.set(1);
        hub.wake(1);
        assertThat(sink.next()).isEqualTo("u1");
        store.add(3);
        hub.wake(1);
        assertThat(sink.next()).isEqualTo("m3");
        assertThat(asked).containsExactly("0/2");
        // 重连带着进度：之前补写的也重推一次
        Sink again = new Sink();
        open(1, "w", 3, store, again);
        assertThat(again.next(2)).containsExactly("s:NEW", "m1");
    }

    @Test
    void withoutAnyWakePollingStillDelivers() throws Exception {
        Store store = new Store();
        Sink sink = new Sink();
        hub(Duration.ofMillis(50), LONG, LONG, 5, 10);
        open(1, "v", 0, store, sink);
        assertThat(sink.next()).isEqualTo("s:NEW");
        store.add(1);
        assertThat(sink.next()).isEqualTo("m1");
    }

    @Test
    void transientReadFailuresLoseNothing() throws Exception {
        Store store = new Store();
        Sink sink = new Sink();
        hub(Duration.ofMillis(20), LONG, LONG, 5, 10);
        open(1, "v", 0, store, sink);
        assertThat(sink.next()).isEqualTo("s:NEW");
        store.failNext.set(3);
        store.add(1);
        assertThat(sink.next()).isEqualTo("m1");
        store.failNext.set(1000);
        assertThat(sink.next()).isEqualTo("end");
        awaitSize(0);
    }

    @Test
    void pingsAndEndsAfterItsLifetime() throws Exception {
        Sink sink = new Sink();
        hub(LONG, Duration.ofMillis(60), Duration.ofMillis(400), 5, 10);
        open(1, "v", 0, new Store(), sink);
        assertThat(sink.next(2)).containsExactly("s:NEW", "ping");
        String last = sink.next();
        while ("ping".equals(last)) {
            last = sink.next();
        }
        assertThat(last).isEqualTo("end");
        awaitSize(0);
    }

    @Test
    void atMostFivePerViewerAndClosingFreesThePlace() throws Exception {
        hub(LONG, LONG, LONG, 5, 10);
        Store store = new Store();
        List<ChatStreamSubscription> open = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            open.add(open(1, "v", 0, store, new Sink()));
        }
        assertThatThrownBy(() -> open(1, "v", 0, store, new Sink()))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("COMMON_RATE_LIMITED"));
        // 别的观看者、别的会话不受影响
        open(1, "agent", 0, store, new Sink());
        open(2, "v", 0, store, new Sink());
        open.getFirst().close();
        open.getFirst().close();
        assertThat(hub.size()).isEqualTo(6);
        open(1, "v", 0, store, new Sink());
        assertThat(hub.size()).isEqualTo(7);
    }

    /** 买家总额用尽挤不掉坐席；同一 IP 另有上限，释放后恢复。 */
    @Test
    void buyersCannotUseUpTheStaffShareAndOneAddressIsCapped() {
        hub(new Limits(LONG, LONG, LONG, LONG, LONG, 5, 2, 3, 1, 8));
        ChatStreamSubscription first = hub.open(1, Lane.BUYER, "v1", "203.0.113.7", 0, new Store(), new Sink());
        hub.open(2, Lane.BUYER, "v2", "203.0.113.7", 0, new Store(), new Sink());
        refused(() -> hub.open(3, Lane.BUYER, "v3", "203.0.113.7", 0, new Store(), new Sink()));
        hub.open(3, Lane.BUYER, "v3", "203.0.113.8", 0, new Store(), new Sink());
        refused(() -> hub.open(4, Lane.BUYER, "v4", "203.0.113.9", 0, new Store(), new Sink()));
        hub.open(1, Lane.STAFF, "a:1", null, 0, new Store(), new Sink());
        refused(() -> hub.open(2, Lane.STAFF, "a:2", null, 0, new Store(), new Sink()));
        first.close();
        hub.open(4, Lane.BUYER, "v4", "203.0.113.7", 0, new Store(), new Sink());
        assertThat(hub.size()).isEqualTo(4);
    }

    static void refused(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call)
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("COMMON_RATE_LIMITED"));
    }

    /** 同一会话的多条连接合并成一次读，且合并不会拿到唤醒之前的快照。 */
    @Test
    void tabsOfOneSessionShareReadsWithoutMissingTheWake() throws Exception {
        Store store = new Store();
        store.readMillis = 40;
        hub(LONG, LONG, LONG, 5, 10);
        List<Sink> sinks = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            Sink s = new Sink();
            sinks.add(s);
            open(1, "v", 0, store, s);
        }
        for (Sink s : sinks) {
            assertThat(s.next()).isEqualTo("s:NEW");
        }
        for (int n = 1; n <= 10; n++) {
            store.add(n);
            hub.wake(1);
            for (Sink s : sinks) {
                assertThat(s.next()).isEqualTo("m" + n);
            }
        }
        assertThat(store.maxInFlight.get()).isLessThanOrEqualTo(2);
        // 每条连接各读一次要 55 次；合并后同一进度每轮至多两批
        assertThat(store.reads.get()).isLessThan(45);
    }

    /** 不同会话同时读库不超过上限。 */
    @Test
    void databaseReadsAreBounded() throws Exception {
        Store store = new Store();
        store.readMillis = 30;
        hub(new Limits(LONG, LONG, LONG, LONG, LONG, 5, 100, 100, 2, 3));
        List<Sink> sinks = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            Sink s = new Sink();
            sinks.add(s);
            open(100 + i, "v" + i, 0, store, s);
        }
        for (Sink s : sinks) {
            assertThat(s.next()).isEqualTo("s:NEW");
        }
        assertThat(store.maxInFlight.get()).isLessThanOrEqualTo(3);
    }

    /** 定期复核：不能再看就结束；接口层的条件同样算。 */
    @Test
    void theRightToWatchIsCheckedAgain() throws Exception {
        for (boolean byListener : List.of(false, true)) {
            hub(new Limits(LONG, LONG, LONG, LONG, Duration.ofMillis(50), 5, 100, 10, 2, 8));
            Store store = new Store();
            Sink sink = new Sink();
            open(1, "v", 0, store, sink);
            assertThat(sink.next()).isEqualTo("s:NEW");
            if (byListener) {
                sink.allowed = false;
            } else {
                store.allowed = false;
            }
            assertThat(sink.next()).isEqualTo("end");
            awaitSize(0);
        }
    }

    @Test
    void aBrokenClientOrAFailingListenerIsReleasedAndAlwaysEnded() throws Exception {
        hub(LONG, LONG, LONG, 5, 10);
        for (boolean bug : List.of(false, true)) {
            Store store = new Store();
            Sink sink = new Sink();
            open(1, "v", 0, store, sink);
            assertThat(sink.next()).isEqualTo("s:NEW");
            if (bug) {
                sink.bug = new IllegalArgumentException("serialization");
            } else {
                sink.broken = true;
            }
            store.add(1);
            hub.wake(1);
            assertThat(sink.next()).isEqualTo("end");
            awaitSize(0);
        }
    }

    @Test
    void aSessionThatDisappearsEndsTheStream() throws Exception {
        Store store = new Store();
        Sink sink = new Sink();
        hub(LONG, LONG, LONG, 5, 10);
        open(1, "v", 0, store, sink);
        assertThat(sink.next()).isEqualTo("s:NEW");
        store.gone = true;
        hub.wake(1);
        assertThat(sink.next()).isEqualTo("end");
        awaitSize(0);
    }

    @Test
    void shutdownEndsEveryStreamAndRefusesNewOnes() throws Exception {
        Sink sink = new Sink();
        hub(LONG, LONG, LONG, 5, 10);
        open(1, "v", 0, new Store(), sink);
        assertThat(sink.next()).isEqualTo("s:NEW");
        hub.stop();
        assertThat(sink.next()).isEqualTo("end");
        awaitSize(0);
        assertThatThrownBy(() -> open(1, "v", 0, new Store(), new Sink())).isInstanceOf(BizException.class);
    }

    @Test
    void progressIsReportedAsSeen() throws Exception {
        Store store = new Store();
        store.add(1);
        store.add(2);
        Sink sink = new Sink();
        hub(LONG, LONG, LONG, 5, 10);
        open(1, "v", 0, store, sink);
        sink.next(3);
        hub.stop();
        awaitSize(0);
        assertThat(store.seen).isEqualTo(List.of(2));
    }
}
