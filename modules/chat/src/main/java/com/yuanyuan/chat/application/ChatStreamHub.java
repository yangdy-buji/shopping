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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * 下行连接（设计 22-B2B 贸易站 §6.3）：每条连接一个虚拟线程，按 seq 读库推送。收到唤醒（本实例提交或 Redis 频道）立即读，
 * 没有唤醒也每 3 秒读一次，所以 Redis 不可用、别的实例写入都不会丢；不在内存里排队消息，重启后客户端带上 seq 重连即补齐。
 * 15 秒心跳，单连接 10 分钟正常结束由客户端重连，每 30 秒复核一次还能不能看。
 *
 * <p>上限（每实例）：同一会话同一观看者 5 条；买家合计 800 条、同一 IP 20 条；坐席另留 200 条。超出由客户端改轮询。
 * 读库最多 8 个并发，同一会话同一视角、同一进度的多条连接合并成一次读。传输无关：买家与坐席的接口层各自接到 SSE。
 */
@Component
public class ChatStreamHub implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(ChatStreamHub.class);

    /** 连续读失败这么多次就断开，由客户端重连。 */
    private static final int MAX_READ_FAILURES = 5;

    private final Limits limits;
    private final Semaphore reads;

    private final Object lock = new Object();
    private final Map<Long, Set<Stream<?>>> streams = new HashMap<>();
    private final Map<String, Integer> perIp = new HashMap<>();
    private final Map<Lane, Integer> perLane = new HashMap<>();
    private volatile boolean draining;
    private volatile boolean running;

    private final Object batchLock = new Object();
    private final Map<BatchKey, Batch> batches = new HashMap<>();

    /** @param seenEvery 记买家在线的间隔；@param checkEvery 复核还能不能看的间隔 */
    record Limits(
            Duration poll,
            Duration ping,
            Duration maxLife,
            Duration seenEvery,
            Duration checkEvery,
            int perViewer,
            int perIp,
            int buyerTotal,
            int staffTotal,
            int dbReads) {}

    @Autowired
    ChatStreamHub(
            @Value("${shop.chat.stream.poll:PT3S}") Duration poll,
            @Value("${shop.chat.stream.ping:PT15S}") Duration ping,
            @Value("${shop.chat.stream.max-life:PT10M}") Duration maxLife,
            @Value("${shop.chat.stream.seen-every:PT30S}") Duration seenEvery,
            @Value("${shop.chat.stream.check-every:PT30S}") Duration checkEvery,
            @Value("${shop.chat.stream.per-viewer:5}") int perViewer,
            @Value("${shop.chat.stream.per-ip:20}") int perIp,
            @Value("${shop.chat.stream.buyer-total:800}") int buyerTotal,
            @Value("${shop.chat.stream.staff-total:200}") int staffTotal,
            @Value("${shop.chat.stream.db-reads:8}") int dbReads) {
        this(new Limits(poll, ping, maxLife, seenEvery, checkEvery, perViewer, perIp, buyerTotal, staffTotal, dbReads));
    }

    ChatStreamHub(Limits limits) {
        this.limits = limits;
        this.reads = new Semaphore(limits.dbReads(), true);
    }

    /** 名额分两份，买家再多也挤不掉坐席。 */
    enum Lane {
        BUYER,
        STAFF
    }

    /** 一条连接的数据来源。同一会话同一 Lane 的来源读出来的内容相同（据此合并读），因人而异的判断放在 {@link #allowed}。 */
    interface Source<S> {

        /** 会话与 seq 大于 after 的消息（升序）；会话不再可读返回空，连接正常结束。 */
        Optional<Frame<S>> read(int after);

        /** 序号不大于 uptoSeq、在 rev 之后补写过译文的消息：已推过的也再推一次（只有坐席连接用）。 */
        default List<ChatMessageView> updated(int rev, int uptoSeq) {
            return List.of();
        }

        /** 这个观看者还能不能看。 */
        boolean allowed();

        boolean sameState(S before, S now);

        /** 已推送到这个序号；连接存续期间也定期调用。 */
        void seen(int seq);
    }

    /**
     * @param more 还有没读完的消息，推完立即再读
     * @param rev 译文补写的次数；变大时用 {@link Source#updated} 取改过的消息重推。不重推的视角恒为 0
     */
    record Frame<S>(S session, List<ChatMessageView> messages, boolean more, int rev) {

        Frame(S session, List<ChatMessageView> messages, boolean more) {
            this(session, messages, more, 0);
        }
    }

    /** @param clientIp 为空不按 IP 计 */
    <S> ChatStreamSubscription open(
            long sessionId,
            Lane lane,
            String viewer,
            String clientIp,
            int after,
            Source<S> source,
            ChatStreamListener<S> listener) {
        Stream<S> s = new Stream<>(sessionId, lane, viewer, clientIp, Math.max(0, after), source, listener);
        synchronized (lock) {
            if (draining) {
                throw new BizException(ChatError.CHAT_DISABLED);
            }
            Set<Stream<?>> same = streams.getOrDefault(sessionId, Set.of());
            long mine = same.stream().filter(x -> x.viewer.equals(viewer)).count();
            int laneMax = lane == Lane.BUYER ? limits.buyerTotal() : limits.staffTotal();
            if (mine >= limits.perViewer()
                    || perLane.getOrDefault(lane, 0) >= laneMax
                    || (clientIp != null && perIp.getOrDefault(clientIp, 0) >= limits.perIp())) {
                throw new BizException(CommonError.COMMON_RATE_LIMITED);
            }
            streams.computeIfAbsent(sessionId, k -> new HashSet<>()).add(s);
            perLane.merge(lane, 1, Integer::sum);
            if (clientIp != null) {
                perIp.merge(clientIp, 1, Integer::sum);
            }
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
            return perLane.values().stream().mapToInt(Integer::intValue).sum();
        }
    }

    private void remove(Stream<?> s) {
        synchronized (lock) {
            Set<Stream<?>> same = streams.get(s.sessionId);
            if (same == null || !same.remove(s)) {
                return;
            }
            if (same.isEmpty()) {
                streams.remove(s.sessionId);
            }
            perLane.merge(s.lane, -1, Integer::sum);
            if (s.clientIp != null) {
                perIp.computeIfPresent(s.clientIp, (k, n) -> n <= 1 ? null : n - 1);
            }
        }
    }

    // ---------------------------------------------------------------- 合并读

    private record BatchKey(long sessionId, Lane lane, int after) {}

    private static final class Batch {
        /** 正在排队、还没开始读的一批；开始读之后到达的归下一批，所以谁都不会拿到比自己的唤醒更早的快照。 */
        CompletableFuture<Optional<Frame<?>>> waiting;

        final Semaphore turn = new Semaphore(1);
        int users;
    }

    private <S> Optional<Frame<S>> load(long sessionId, Lane lane, int after, Source<S> source)
            throws InterruptedException {
        BatchKey key = new BatchKey(sessionId, lane, after);
        Batch batch;
        CompletableFuture<Optional<Frame<?>>> result;
        boolean lead;
        synchronized (batchLock) {
            batch = batches.computeIfAbsent(key, k -> new Batch());
            batch.users++;
            lead = batch.waiting == null;
            if (lead) {
                batch.waiting = new CompletableFuture<>();
            }
            result = batch.waiting;
        }
        try {
            if (lead) {
                read(batch, result, after, source);
            }
            @SuppressWarnings("unchecked")
            Optional<Frame<S>> frame = (Optional<Frame<S>>) (Optional<?>) result.join();
            return frame;
        } catch (CompletionException e) {
            throw e.getCause() instanceof RuntimeException r ? r : e;
        } finally {
            synchronized (batchLock) {
                if (--batch.users == 0) {
                    batches.remove(key);
                }
            }
        }
    }

    private void read(Batch batch, CompletableFuture<Optional<Frame<?>>> result, int after, Source<?> source)
            throws InterruptedException {
        boolean turn = false;
        boolean permit = false;
        try {
            batch.turn.acquire();
            turn = true;
            reads.acquire();
            permit = true;
            closeBatch(batch, result);
            Optional<? extends Frame<?>> frame = source.read(after);
            result.complete(frame.map(f -> f));
        } catch (RuntimeException | Error e) {
            result.completeExceptionally(e);
        } catch (InterruptedException e) {
            result.completeExceptionally(new IllegalStateException("interrupted"));
            throw e;
        } finally {
            closeBatch(batch, result);
            if (permit) {
                reads.release();
            }
            if (turn) {
                batch.turn.release();
            }
        }
    }

    private void closeBatch(Batch batch, CompletableFuture<Optional<Frame<?>>> result) {
        synchronized (batchLock) {
            if (batch.waiting == result) {
                batch.waiting = null;
            }
        }
    }

    /** 读库以外的库操作同样占一个名额。 */
    private <T> T guarded(Supplier<T> work) throws InterruptedException {
        reads.acquire();
        try {
            return work.get();
        } finally {
            reads.release();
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
        final Lane lane;
        final String viewer;
        final String clientIp;
        final Source<S> source;
        final ChatStreamListener<S> listener;
        final Semaphore signal = new Semaphore(0);
        private int cursor;
        /** 从 0 起：连上之前刚补写的译文也重推一次，客户端按序号覆盖即可。 */
        private int rev;

        private S last;
        private volatile boolean closed;

        Stream(
                long sessionId,
                Lane lane,
                String viewer,
                String clientIp,
                int after,
                Source<S> source,
                ChatStreamListener<S> listener) {
            this.sessionId = sessionId;
            this.lane = lane;
            this.viewer = viewer;
            this.clientIp = clientIp;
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
            try {
                loop();
            } catch (IOException e) {
                // 客户端已断开（写失败）：正常情况，只释放
                log.debug("chat stream closed by the client, session={}", sessionId);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException e) {
                if (closed) {
                    // 容器已结束这个响应，正在写的这一下失败
                    log.debug("chat stream already closed, session={}", sessionId);
                } else {
                    log.warn("chat stream failed, session={}", sessionId, e);
                }
            } finally {
                remove(this);
                try {
                    listener.onEnd();
                } catch (RuntimeException e) {
                    log.debug("chat stream end failed: {}", e.getClass().getSimpleName());
                }
            }
        }

        private void loop() throws IOException, InterruptedException {
            long started = System.nanoTime();
            long lastPing = started;
            long lastRead = started;
            long lastCheck = started;
            long lastSeen = started - limits.seenEvery().toNanos();
            int seenCursor = cursor;
            int failures = 0;
            boolean due = true;
            while (!closed) {
                boolean more = false;
                if (due) {
                    // 先清信号再读：读之后到达的唤醒不会丢
                    signal.drainPermits();
                    lastRead = System.nanoTime();
                    Optional<Frame<S>> read = null;
                    List<ChatMessageView> updated = List.of();
                    try {
                        read = load(sessionId, lane, cursor, source);
                        if (read.isPresent() && read.get().rev() > rev && cursor > 0) {
                            updated = guarded(() -> source.updated(rev, cursor));
                        }
                        failures = 0;
                    } catch (RuntimeException e) {
                        // 数据库一时不可用：下一轮再读，cursor 没动就不会丢
                        read = null;
                        if (++failures >= MAX_READ_FAILURES) {
                            log.warn("chat stream read failed, session={}", sessionId, e);
                            return;
                        }
                    }
                    if (read != null) {
                        if (read.isEmpty()) {
                            return;
                        }
                        more = push(read.get(), updated);
                    }
                }
                long now = System.nanoTime();
                if (failures == 0
                        && (cursor != seenCursor
                                || now - lastSeen >= limits.seenEvery().toNanos())) {
                    lastSeen = now;
                    seenCursor = cursor;
                    seen();
                }
                if (draining || now - started >= limits.maxLife().toNanos()) {
                    return;
                }
                if (now - lastCheck >= limits.checkEvery().toNanos()) {
                    lastCheck = now;
                    if (!allowed()) {
                        return;
                    }
                }
                if (now - lastPing >= limits.ping().toNanos()) {
                    listener.onPing();
                    lastPing = now;
                }
                if (more) {
                    due = true;
                    continue;
                }
                long wait = limits.poll().toNanos() - (now - lastRead);
                wait = Math.min(wait, limits.ping().toNanos() - (now - lastPing));
                wait = Math.min(wait, limits.maxLife().toNanos() - (now - started));
                wait = Math.min(wait, limits.checkEvery().toNanos() - (now - lastCheck));
                boolean signalled = signal.tryAcquire(Math.max(1, wait), TimeUnit.NANOSECONDS);
                due = signalled || System.nanoTime() - lastRead >= limits.poll().toNanos();
            }
        }

        private void seen() throws InterruptedException {
            try {
                guarded(() -> {
                    source.seen(cursor);
                    return null;
                });
            } catch (RuntimeException e) {
                log.warn("chat stream seen update failed: {}", e.getClass().getSimpleName());
            }
        }

        /** 复核本身出错（库或 Redis 一时不可用）不算不能看，下一次再核。 */
        private boolean allowed() throws InterruptedException {
            try {
                return guarded(() -> source.allowed() && listener.allowed());
            } catch (RuntimeException e) {
                log.warn("chat stream check failed: {}", e.getClass().getSimpleName());
                return true;
            }
        }

        private boolean push(Frame<S> frame, List<ChatMessageView> updated) throws IOException {
            if (last == null || !source.sameState(last, frame.session())) {
                listener.onSession(frame.session());
            }
            last = frame.session();
            rev = Math.max(rev, frame.rev());
            for (ChatMessageView m : updated) {
                if (closed) {
                    return false;
                }
                listener.onUpdate(m);
            }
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
