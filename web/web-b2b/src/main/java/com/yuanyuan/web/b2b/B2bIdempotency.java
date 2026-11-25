package com.yuanyuan.web.b2b;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.crypto.SecurityKeys;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.idempotency.IdempotencyKey;
import com.yuanyuan.common.idempotency.IdempotencyStore;
import com.yuanyuan.common.web.auth.Auth;
import jakarta.servlet.http.HttpServletRequest;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * B2B 写接口的入口幂等（请求头 Idempotency-Key，API 与鉴权规范 §5；做法同 web-buyer 的 BuyerIdempotency）：按（调用方、接口、Key）
 * 记录 24 小时；处理中 409，已完成返回首次结果，同一 Key 不同请求体 422。没有带 Key 时照常执行。
 * 返回体会存进 Redis，不得含联系方式与留言。
 */
@Component
public class B2bIdempotency {

    private final IdempotencyStore store;
    private final JsonMapper json;
    private final SecurityKeys keys;

    B2bIdempotency(IdempotencyStore store, JsonMapper json, SecurityKeys keys) {
        this.store = store;
        this.json = json;
        this.keys = keys;
    }

    /** 调用方：已登录为 {@code b2b:联系人 id}，匿名为 {@code v:} + 来源 IP 的 HMAC（IP 空间小，裸哈希可枚举还原）。 */
    public String caller(HttpServletRequest request) {
        return Auth.b2bContactOptional(request)
                .map(p -> "b2b:" + p.accountId())
                .orElseGet(() -> "v:"
                        + Hashes.hmacSha256Hex(keys.hmacKey(), "b2b-caller:" + EdgeClient.ip(request))
                                .substring(0, 32));
    }

    /** 必须带 Key 的接口先调：空或格式不对 400。 */
    public static void requireValid(String clientKey) {
        if (!IdempotencyKey.isValidClientKey(clientKey)) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webB2b.idempotencyKeyFormat"));
        }
    }

    public <T> T run(String caller, String endpoint, String clientKey, Object body, Class<T> type, Supplier<T> action) {
        if (clientKey == null || clientKey.isBlank()) {
            return action.get();
        }
        requireValid(clientKey);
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
