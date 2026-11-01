package com.yuanyuan.common.idempotency;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 幂等记录的键：调用方身份（如 buyer:123、merchant-key:ab12cd34）+ 接口（如 POST /api/buyer/v1/orders）+ 客户端 Key。
 */
public record IdempotencyKey(String caller, String endpoint, String clientKey) {

    private static final Pattern CLIENT_KEY = Pattern.compile("[A-Za-z0-9_\\-]{8,64}");

    public IdempotencyKey {
        Objects.requireNonNull(caller, "caller");
        Objects.requireNonNull(endpoint, "endpoint");
        Objects.requireNonNull(clientKey, "clientKey");
        if (!CLIENT_KEY.matcher(clientKey).matches()) {
            throw new IllegalArgumentException("Idempotency-Key must be 8-64 chars of [A-Za-z0-9_-]");
        }
    }

    public static boolean isValidClientKey(String clientKey) {
        return clientKey != null && CLIENT_KEY.matcher(clientKey).matches();
    }

    /** Redis 键，如 idem:buyer:123:POST /api/buyer/v1/orders:550e8400-…。 */
    public String redisKey() {
        return "idem:" + caller + ":" + endpoint + ":" + clientKey;
    }
}
