package com.yuanyuan.user.domain;

/** 商家 API Key 状态（open_api_key.status，库里存枚举名）。过期读时判定后置 EXPIRED。 */
public enum ApiKeyStatus {
    ACTIVE,
    REVOKED,
    EXPIRED;

    public boolean is(String stored) {
        return name().equals(stored);
    }
}
