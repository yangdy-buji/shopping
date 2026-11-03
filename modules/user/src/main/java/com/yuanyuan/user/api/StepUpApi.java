package com.yuanyuan.user.api;

import java.time.Instant;

/**
 * 敏感查看前的二次验证（专题“虚拟商品与租赁”“安全发放”：查看数字凭证前须二次验证；迭代 5 切片 5A，变更 iteration-5 #11）。
 * 调用方 web-buyer：{@link #start} 向账号邮箱发 6 位验证码（otp_challenge.purpose = VIEW_CREDENTIAL）→ {@link #verify} 校验后签发
 * 10 分钟有效的验证令牌（shop-common-core SignedTokens，用途 step-up:VIEW_CREDENTIAL，主题 = 用户 id），履约 viewCredential 用同一 HMAC 密钥验签。
 */
public interface StepUpApi {

    /** 验证令牌用途（与履约验签一致）。 */
    String VIEW_CREDENTIAL_PURPOSE = "step-up:VIEW_CREDENTIAL";

    StartView start(long userId, String ip, String deviceId);

    TokenView verify(long userId, long challengeId, String code);

    /** @param maskedEmail 验证码发往的邮箱（掩码） */
    record StartView(String challengeId, String maskedEmail, int cooldownSeconds) {}

    record TokenView(String token, Instant expiresAt) {
        @Override
        public String toString() {
            return "TokenView[token=***, expiresAt=" + expiresAt + "]";
        }
    }
}
