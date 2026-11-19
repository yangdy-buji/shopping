package com.yuanyuan.web.buyer.trade;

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
 * 买家写接口的入口幂等（请求头 Idempotency-Key，API 与鉴权规范 §5）：按（调用方、接口、Key）记录 24 小时；处理中 409，已完成返回首次结果，
 * 同一 Key 不同请求体 422。没有带 Key 时照常执行。用于会合并数量的加购；结算提交以 submitToken、操作列表以 version 与 lineKey 天然幂等。
 */
@Component
public class BuyerIdempotency {

    private final IdempotencyStore store;
    private final JsonMapper json;

    BuyerIdempotency(IdempotencyStore store, JsonMapper json) {
        this.store = store;
        this.json = json;
    }

    public <T> T run(String caller, String endpoint, String clientKey, Object body, Class<T> type, Supplier<T> action) {
        if (clientKey == null || clientKey.isBlank()) {
            return action.get();
        }
        if (!IdempotencyKey.isValidClientKey(clientKey)) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webBuyer.idempotencyKeyFormat"));
        }
        IdempotencyKey key = new IdempotencyKey(caller, endpoint, clientKey);
        String fingerprint = Hashes.sha256Hex(json.writeValueAsString(body));
        IdempotencyStore.Begin begin = store.begin(key, fingerprint);
        if (begin instanceof IdempotencyStore.Begin.Completed c) {
            return json.readValue(c.response(), type);
        }
        if (begin instanceof IdempotencyStore.Begin.InProgress) {
            throw new BizException(CommonError.COMMON_IDEMPOTENCY_IN_PROGRESS);
        }
        if (begin instanceof IdempotencyStore.Begin.Mismatch) {
            throw new BizException(CommonError.COMMON_IDEMPOTENCY_KEY_REUSED);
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
