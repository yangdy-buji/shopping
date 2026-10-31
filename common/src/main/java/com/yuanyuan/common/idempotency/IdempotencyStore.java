package com.yuanyuan.common.idempotency;

import java.time.Duration;
import java.util.Optional;

/**
 * 入口层幂等（请求头 Idempotency-Key，“API 与鉴权规范”§5）：按（调用方身份、接口、Key）记录 24 小时。
 * 处理中的重复请求 → 409；已完成 → 返回首次结果；同一 Key 不同请求体 → 422。
 *
 * <p>只是入口层保护，不替代业务幂等键（submitToken、txn_no、webhook 事件 ID 等以数据库唯一约束兜底）。
 */
public interface IdempotencyStore {

    Duration DEFAULT_TTL = Duration.ofHours(24);

    /**
     * 尝试开始处理。
     *
     * @param key 由 {@link IdempotencyKey} 组装
     * @param requestFingerprint 请求体指纹（如 SHA-256），用于识别同一 Key 不同请求体
     */
    Begin begin(IdempotencyKey key, String requestFingerprint);

    /** 处理成功，记录首次结果（序列化后的响应，含状态码）。 */
    void complete(IdempotencyKey key, String requestFingerprint, String response);

    /** 处理失败且允许客户端重试时释放 Key。 */
    void release(IdempotencyKey key);

    sealed interface Begin {
        /** 获得处理权，继续执行业务。 */
        record Started() implements Begin {}

        /** 同一 Key 正在处理中 → 409 COMMON_IDEMPOTENCY_IN_PROGRESS。 */
        record InProgress() implements Begin {}

        /** 已完成 → 返回首次结果。 */
        record Completed(String response) implements Begin {}

        /** 同一 Key 带不同请求体 → 422 COMMON_IDEMPOTENCY_KEY_REUSED。 */
        record Mismatch() implements Begin {}
    }

    /** 便于调用方取已完成结果。 */
    static Optional<String> completedResponse(Begin begin) {
        return begin instanceof Begin.Completed c ? Optional.of(c.response()) : Optional.empty();
    }
}
