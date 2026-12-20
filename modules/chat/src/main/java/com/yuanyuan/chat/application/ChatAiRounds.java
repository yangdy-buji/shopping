package com.yuanyuan.chat.application;

import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;

/**
 * AI 接待的触发按会话去重（review 2026-12-19 R-04）：一个会话同一时刻只有一条线程在等安静期，同会话连发消息时只更新要答的序号，不再每条消息各起一条线程。
 *
 * <p>只管“等”这一段：等完就登记退出，再去认领和回答，所以回答期间买家又发消息照旧新开一条线程去等（旧的那轮写回时作废），新一轮不用排在旧一轮的模型调用后面。
 *
 * <p>不丢轮次：等的期间又有新序号时，线程用最新序号重新等；登记退出（{@code remove(key, 快照)}）与新触发的登记都是同一个键上的原子操作，
 * 所以新触发要么被在等的线程接走，要么自己新开线程。只在本实例内去重，跨实例仍靠数据库的认领（{@code claimAi}）。
 *
 * @param <T> 等完交给回答的东西（会话行）
 */
final class ChatAiRounds<T> {

    /** 等买家安静下来；不用答（会话不在等 AI、序号已不是最新）返回 null。 */
    @FunctionalInterface
    interface Wait<T> {
        T await(long sessionId, int buyerSeq) throws InterruptedException;
    }

    /** 认领并回答。 */
    @FunctionalInterface
    interface Answer<T> {
        void run(long sessionId, int buyerSeq, T ready);
    }

    /**
     * 会话正在等的那一轮。
     *
     * @param seq 最新的买家消息序号
     * @param hits 第几次触发（让同一序号的再次触发也能和快照区分开）
     */
    private record Pending(int seq, long hits) {}

    private final ConcurrentHashMap<Long, Pending> pending = new ConcurrentHashMap<>();
    private final Wait<T> wait;
    private final Answer<T> answer;
    private final BiConsumer<Long, Runnable> starter;
    private final BiConsumer<Long, Throwable> onError;

    /**
     * @param starter 起线程（会话号、线程体）
     * @param onError 等或回答抛了运行时异常或 Error（会话号、异常）；这条线程到此为止，之后的触发新开线程
     */
    ChatAiRounds(
            Wait<T> wait, Answer<T> answer, BiConsumer<Long, Runnable> starter, BiConsumer<Long, Throwable> onError) {
        this.wait = wait;
        this.answer = answer;
        this.starter = starter;
        this.onError = onError;
    }

    /** 有一条等回答的买家消息：会话已有线程在等时只更新序号。 */
    void trigger(long sessionId, int buyerSeq) {
        boolean[] start = {false};
        pending.compute(sessionId, (id, p) -> {
            if (p == null) {
                start[0] = true;
                return new Pending(buyerSeq, 1);
            }
            return new Pending(Math.max(p.seq(), buyerSeq), p.hits() + 1);
        });
        if (!start[0]) {
            return;
        }
        try {
            starter.accept(sessionId, () -> run(sessionId));
        } catch (RuntimeException | Error e) {
            // 线程没起来：撤掉登记，否则这个会话之后的触发都会以为有人在等
            pending.remove(sessionId);
            throw e;
        }
    }

    private void run(long sessionId) {
        Pending p = pending.get(sessionId);
        while (p != null) {
            T ready;
            try {
                ready = wait.await(sessionId, p.seq());
            } catch (InterruptedException e) {
                pending.remove(sessionId);
                Thread.currentThread().interrupt();
                return;
            } catch (RuntimeException | Error e) {
                onError.accept(sessionId, e);
                // 这一轮交给扫描重排；失败期间来了新触发的接着等它，不丢
                p = pending.remove(sessionId, p) ? null : pending.get(sessionId);
                continue;
            }
            Pending left = leave(sessionId, p);
            if (left != null) {
                // 等的期间来了更新的序号：按它重新等
                p = left;
                continue;
            }
            // 已登记退出：之后的触发会新开线程
            if (ready != null) {
                try {
                    answer.run(sessionId, p.seq(), ready);
                } catch (RuntimeException | Error e) {
                    onError.accept(sessionId, e);
                }
            }
            return;
        }
    }

    /**
     * 等完后登记退出。
     *
     * @return null 表示已退出（期间没有更新的序号；同一序号的重复触发一并带走）；否则是要接着等的那一轮
     */
    private Pending leave(long sessionId, Pending waited) {
        while (true) {
            Pending cur = pending.get(sessionId);
            if (cur == null) {
                return null;
            }
            if (cur.seq() != waited.seq()) {
                return cur;
            }
            if (pending.remove(sessionId, cur)) {
                return null;
            }
        }
    }

    /** 有线程在等的会话数（测试与排障用）。 */
    int waiting() {
        return pending.size();
    }
}
