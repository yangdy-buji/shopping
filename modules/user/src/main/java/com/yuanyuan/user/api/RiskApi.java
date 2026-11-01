package com.yuanyuan.user.api;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * 风控（用户、商家与权限“风控”）。调用方：用户服务自身（SEND_OTP、SIGN_UP）；交易（SUBMIT_ORDER、提交时 verifyChallenge、
 * CONFIRM_PAYMENT、ORDER_ADDRESS_CHANGE）；营销（CLAIM_COUPON、REDEEM_CODE）；售后（refundRisk）。接口模块与支付不直接调用。
 * 迭代 2 最小版：黑名单 + 频率规则（设计变更 iteration-2 #28），人机验证挑战留到上线加固。
 */
public interface RiskApi {

    /** 只判定不处置；幂等键 requestId；耗时目标 &lt; 30ms，超时按 ALLOW 降级并告警。 */
    RiskAssessment assess(RiskAssessRequest request);

    /** 校验人机验证令牌（Turnstile / hCaptcha），通过后回写 risk_decision.challenge_passed。 */
    boolean verifyChallenge(String requestId, String challengeToken, String ip);

    /** 取合并身份键；paymentIdentity 由交易在 checkPaymentRisk 时传入。 */
    IdentityKeys identityKeys(Long buyerId, Long addressId, String deviceId, PaymentIdentity paymentIdentity);

    /** 退款风险分与滥用名单状态（调用方：售后）。 */
    RefundRiskView refundRisk(long buyerId);

    boolean isBlocked(BlockType type, String rawValue);

    enum RiskScene {
        SEND_OTP,
        SIGN_UP,
        SUBMIT_ORDER,
        CONFIRM_PAYMENT,
        ORDER_ADDRESS_CHANGE,
        CLAIM_COUPON,
        REDEEM_CODE
    }

    enum RiskVerdict {
        ALLOW,
        CHALLENGE,
        BLOCK
    }

    enum BlockType {
        ACCOUNT,
        EMAIL_DOMAIN,
        ADDRESS,
        DEVICE,
        IP,
        CARD
    }

    /** email 只用于判定（哈希比对），不落日志、不进事件。 */
    record RiskAssessRequest(
            String requestId,
            RiskScene scene,
            String actorType,
            String actorId,
            String email,
            Long addressId,
            String ip,
            String deviceId,
            String bizNo,
            Map<String, String> attributes) {}

    record RiskAssessment(RiskVerdict verdict, List<String> reasonCodes, int score, String challengeProvider) {}

    /** type = CARD / WALLET / PAYPAL；hash 为支付方式指纹的哈希。 */
    record PaymentIdentity(String type, String hash) {}

    record IdentityKeys(String accountHash, String addressHash, String paymentIdentityHash, String deviceHash) {
        public List<String> nonNull() {
            return Stream.of(accountHash, addressHash, paymentIdentityHash, deviceHash)
                    .filter(Objects::nonNull)
                    .toList();
        }
    }

    /** level = LOW / MEDIUM / HIGH。 */
    record RefundRiskView(long buyerId, String level, boolean abuseListed, int inrCount90d, BigDecimal refundRate) {}
}
