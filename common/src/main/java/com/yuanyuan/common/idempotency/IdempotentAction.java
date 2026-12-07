package com.yuanyuan.common.idempotency;

import java.util.function.Function;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 入口幂等“首次请求”的执行段（各接口模块的 XxxIdempotency 在 begin 返回 Started 之后调用，变更 iteration-5 #824）：
 *
 * <ul>
 *   <li>业务失败：释放 Key（客户端可用同一 Key 重试）后原样抛出；释放本身失败只记 WARN，不盖住业务异常
 *   <li>业务成功、回写结果失败（Redis 抖动、结果序列化失败）：只记 WARN，照常返回结果，<b>不释放 Key</b>。
 *       业务已经提交，释放后客户端用同一 Key 重试会再执行一遍（重复加购、重复建单）；保留“处理中”标记到期前重试得到 409，
 *       到期后由各接口自己的领域幂等兜底
 * </ul>
 *
 * 日志只带接口名与异常类名，不带 Key 与请求内容。
 */
public final class IdempotentAction {

    private static final Logger log = LoggerFactory.getLogger(IdempotentAction.class);

    private IdempotentAction() {}

    public static <T> T run(
            IdempotencyStore store,
            IdempotencyKey key,
            String fingerprint,
            Supplier<T> action,
            Function<T, String> serialize) {
        T result;
        try {
            result = action.get();
        } catch (RuntimeException e) {
            try {
                store.release(key);
            } catch (RuntimeException ex) {
                warn("release", key, ex);
            }
            throw e;
        }
        try {
            store.complete(key, fingerprint, serialize.apply(result));
        } catch (RuntimeException e) {
            warn("complete", key, e);
        }
        return result;
    }

    private static void warn(String step, IdempotencyKey key, RuntimeException e) {
        log.warn(
                "idempotency store unavailable: step={} endpoint={} cause={}",
                step,
                key.endpoint(),
                e.getClass().getSimpleName());
    }
}
