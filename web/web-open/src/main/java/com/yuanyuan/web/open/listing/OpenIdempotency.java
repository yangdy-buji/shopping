package com.yuanyuan.web.open.listing;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.idempotency.IdempotencyKey;
import com.yuanyuan.common.idempotency.IdempotencyStore;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * 入口层幂等（请求头 Idempotency-Key，API 与鉴权规范 §5）：按（API Key 前缀、接口、Key）记录 24 小时；
 * 处理中 409、已完成返回首次结果、同 Key 不同请求体 422。失败时释放 Key 允许重试。业务幂等另由 (seller, externalRef, revision) 保证。
 */
@Component
class OpenIdempotency {

    private final IdempotencyStore store;
    private final JsonMapper json;

    OpenIdempotency(IdempotencyStore store, JsonMapper json) {
        this.store = store;
        this.json = json;
    }

    <T> T run(String caller, String endpoint, String clientKey, String body, Class<T> type, Supplier<T> action) {
        if (clientKey == null || clientKey.isBlank()) {
            return action.get();
        }
        if (!IdempotencyKey.isValidClientKey(clientKey)) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webOpen.idempotencyKey"));
        }
        IdempotencyKey key = new IdempotencyKey(caller, endpoint, clientKey);
        String fingerprint = Hashes.sha256Hex(body == null ? "" : body);
        switch (store.begin(key, fingerprint)) {
            case IdempotencyStore.Begin.Completed(String response) -> {
                return json.readValue(response, type);
            }
            case IdempotencyStore.Begin.InProgress() ->
                throw new BizException(CommonError.COMMON_IDEMPOTENCY_IN_PROGRESS);
            case IdempotencyStore.Begin.Mismatch() -> throw new BizException(CommonError.COMMON_IDEMPOTENCY_KEY_REUSED);
            case IdempotencyStore.Begin.Started() -> {
                // 首次请求：执行业务并记录结果
            }
        }
        try {
            T result = action.get();
            store.complete(key, fingerprint, json.writeValueAsString(result));
            return result;
        } catch (RuntimeException e) {
            store.release(key);
            throw e;
        }
    }
}
