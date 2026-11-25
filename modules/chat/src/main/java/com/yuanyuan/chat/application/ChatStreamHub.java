package com.yuanyuan.chat.application;

import com.yuanyuan.chat.api.ChatError;
import com.yuanyuan.chat.api.ChatMessageView;
import com.yuanyuan.chat.api.ChatStreamListener;
import com.yuanyuan.chat.api.ChatStreamSubscription;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * 下行连接（设计 22-B2B 贸易站 §6.3）：每条连接一个虚拟线程，按 seq 读库推送。收到唤醒（本实例提交或 Redis 频道）立即读，
 * 没有唤醒也每 3 秒读一次，所以 Redis 不可用、别的实例写入都不会丢；不在内存里排队消息，重启后客户端带上 seq 重连即补齐。
 * 15 秒心跳，单连接 10 分钟正常结束由客户端重连。同一会话同一观看者最多 5 条（每实例），超出由客户端改轮询。
 * 传输无关：买家与坐席的接口层各自接到 SSE。
 */
@Component
public class ChatStreamHub implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(ChatStreamHub.class);

    /** 连续读失败这么多次就断开，由客户端重连。 */
    private static final int MAX_READ_FAILURES = 5;

    private final Duration poll;
    private final Duration ping;
    private final Duration maxLife;
    private final Duration seenEvery;
    private final int perViewer;
    private final int total;

    private final Object lock = new Object();
    private final Map<Long, Set<Stream<?>>> streams = new HashMap<>();
    private int count;
    private volatile boolean draining;
    private volatile boolean running;

    ChatStreamHub(
            @Value("${shop.chat.stream.poll:PT3S}") Duration poll,
            @Value("${shop.chat.stream.ping:PT15S}") Duration ping,
            @Value("${shop.chat.stream.max-life:PT10M}") Duration maxLife,
            @Value("${shop.chat.stream.seen-every:PT30S}") Duration seenEvery,
            @Value("${shop.chat.stream.per-viewer:5}") int perViewer,
            @Value("${shop.chat.stream.total:1000}") int total) {
        this.poll = poll;
        this.ping = ping;
        this.maxLife = maxLife;
        this.seenEvery = seenEvery;
        this.perViewer = perViewer;
        this.total = total;
    }

    /** 一条连接的数据来源。 */
    interface Source<S> {

        /** 会话与 seq 大于 after 的消息（升序）；会话不再可读返回空，连接正常结束。 */
        Optional<Frame<S>> read(int after);

        boolean sameState(S before, S now);

        /** 已推送到这个序号；连接存续期间也定期调用。 */
        void seen(int seq);
    }

    /** @param more 还有没读完的消息，推完立即再读 */
    record Frame<S>(S session, List<ChatMessageView> messages, boolean more) {}

    <S> ChatStreamSubscription open(
            long sessionId, String viewer, int after, Source<S> source, ChatStreamListener<S> listener) {
        Stream<S> s = new Stream<>(sessionId, viewer, Math.max(0, after), source, listener);
        synchronized (lock) {
            if (draining) {
                throw new BizException(ChatError.CHAT_DISABLED);
            }
            Set<Stream<?>> same = streams.computeIfAbsent(sessionId, k -> new HashSet<>());
            long mine = same.stream().filter(x -> x.viewer.equals(viewer)).count();
            if (mine >= perViewer || count >= total) {
                if (same.isEmpty()) {
                    streams.remove(sessionId);
                }
                throw new BizException(CommonError.COMMON_RATE_LIMITED);
            }
            same.add(s);
            count++;
        }
        Thread.ofVirtual().name("chat-stream-" + sessionId).start(s);
        return s;
    }

    /** 唤醒本实例上等这个会话的连接。 */
    public void wake(long sessionId) {
        synchronized (lock) {
            streams.getOrDefault(sessionId, Set.of()).forEach(s -> s.signal.release());
        }
    }

    /** 当前连接数（指标与测试）。 */
    int size() {
        synchronized (lock) {
            return count;
        }
    }

    private void remove(Stream<?> s) {
        synchronized (lock) {
            Set<Stream<?>> same = streams.get(s.sessionId);
            if (same != null && same.remove(s)) {
                count--;
                if (same.isEmpty()) {
                    streams.remove(s.sessionId);
                }
            }
        }
    }

    // ---------------------------------------------------------------- 生命周期：在 Web 容器优雅停机之前断开，不让它等满

    @Override
    public void start() {
        draining = false;
        running = true;
    }

    @Override
    public void stop() {
        List<Stream<?>> all = new ArrayList<>();
        synchronized (lock) {
            draining = true;
            streams.values().forEach(all::addAll);
        }
        all.forEach(s -> s.signal.release());
        running = false;
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        return Integer.MAX_VALUE;
    }

    private final class Stream<S> implements Runnable, ChatStreamSubscription {

        final long sessionId;
        final String viewer;
        final Source<S> source;
        final ChatStreamListener<S> listener;
        final Semaphore signal = new Semaphore(0);
        private int cursor;
        private S last;
        private volatile boolean closed;

        Stream(long sessionId, String viewer, int after, Source<S> source, ChatStreamListener<S> listener) {
            this.sessionId = sessionId;
            this.viewer = viewer;
            this.cursor = after;
            this.source = source;
            this.listener = listener;
        }

        @Override
        public void close() {
            closed = true;
            remove(this);
            signal.release();
        }

        @Override
        public void run() {
            long started = System.nanoTime();
            long lastPing = started;
            long lastSeen = started - seenEvery.toNanos();
            int seenCursor = cursor;
            int failures = 0;
            boolean end = false;
            boolean due = true;
            long lastRead = started;
            try {
                while (!closed) {
                    boolean more = false;
                    if (due) {
                        // 先清信号再读：读之后到达的唤醒不会丢
                        signal.drainPermits();
                        lastRead = System.nanoTime();
                        Optional<Frame<S>> read = null;
                        try {
                            read = source.read(cursor);
                            failures = 0;
                        } catch (RuntimeException e) {
                            // 数据库一时不可用：下一轮再读，cursor 没动就不会丢
                            if (++failures >= MAX_READ_FAILURES) {
                                log.warn(
                                        "chat stream read failed, session={} cause={}",
                                        sessionId,
                                        e.getClass().getSimpleName());
                                end = true;
                                break;
                            }
                        }
                        if (read != null) {
                            if (read.isEmpty()) {
                                end = true;
                                break;
                            }
                            more = push(read.get());
                        }
                    }
                    long now = System.nanoTime();
                    if (failures == 0 && (cursor != seenCursor || now - lastSeen >= seenEvery.toNanos())) {
                        lastSeen = now;
                        seenCursor = cursor;
                        seen();
                    }
                    if (draining || now - started >= maxLife.toNanos()) {
                        end = true;
                        break;
                    }
                    if (now - lastPing >= ping.toNanos()) {
                        listener.onPing();
                        lastPing = now;
                    }
                    if (more) {
                        due = true;
                        continue;
                    }
                    long wait = Math.min(
                            poll.toNanos() - (now - lastRead),
                            Math.min(ping.toNanos() - (now - lastPing), maxLife.toNanos() - (now - started)));
                    boolean signalled = signal.tryAcquire(Math.max(1, wait), TimeUnit.NANOSECONDS);
                    due = signalled || System.nanoTime() - lastRead >= poll.toNanos();
                }
            } catch (IOException | IllegalStateException e) {
                // 客户端已断开（写失败，或容器已结束这个响应）：正常情况，只释放
                log.debug(
                        "chat stream closed, session={}: {}",
                        sessionId,
                        e.getClass().getSimpleName());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                remove(this);
                if (end) {
                    listener.onEnd();
                }
            }
        }

        private void seen() {
            try {
                source.seen(cursor);
            } catch (RuntimeException e) {
                log.warn("chat stream seen update failed: {}", e.getClass().getSimpleName());
            }
        }

        private boolean push(Frame<S> frame) throws IOException {
            if (last == null || !source.sameState(last, frame.session())) {
                listener.onSession(frame.session());
            }
            last = frame.session();
            for (ChatMessageView m : frame.messages()) {
                if (closed) {
                    return false;
                }
                if (m.seq() > cursor) {
                    listener.onMessage(m);
                    cursor = m.seq();
                }
            }
            return frame.more();
        }
    }
}
