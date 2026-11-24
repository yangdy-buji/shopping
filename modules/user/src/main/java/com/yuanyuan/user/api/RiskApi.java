package com.yuanyuan.user.api;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * 风控（用户、商家与权限“风控”）。调用方：用户服务自身（SEND_OTP、SIGN_UP）；交易（SUBMIT_ORDER、提交时 verifyChallenge、
 * CONFIRM_PAYMENT、ORDER_ADDRESS_CHANGE）；营销（CLAIM_COUPON、REDEEM_CODE）；售后（refundRisk）；B2B 贸易站（B2B_INQUIRY）。接口模块与支付不直接调用。
 * 迭代 2 最小版：黑名单 + 频率规则（设计变更 iteration-2 #28），人机验证挑战留到上线加固。
 */
public interface RiskApi {

    /** attributes 键：支付方式身份类型（CARD / WALLET / PAYPAL），CONFIRM_PAYMENT 时与 {@link #ATTR_PAYMENT_HASH} 一起传入。 */
    String ATTR_PAYMENT_TYPE = "paymentIdentityType";

    /** attributes 键：支付方式指纹的哈希（与 {@link PaymentIdentity#hash()} 相同），查 CARD 黑名单并按 CARD 维度计频。 */
    String ATTR_PAYMENT_HASH = "paymentIdentityHash";

    /** attributes 键：库存紧张（"true" / "false"），SUBMIT_ORDER 时由交易传入；迭代 2 只记录不参与判定。 */
    String ATTR_LOW_STOCK = "lowStock";

    /**
     * 只判定不处置；幂等键 requestId（同一 requestId 重复调用返回首次结论、不重复计频）；耗时目标 &lt; 30ms，
     * 超时或 Redis / 库故障按 ALLOW 降级（原因码 RISK_DEGRADED）并告警。
     *
     * <p>人机验证未启用（默认）时 CHALLENGE 的 {@code challengeProvider} 为 null，调用方须把 CHALLENGE 当作“稍后再试”拒绝
     * （抛 {@code RISK_CHALLENGE_REQUIRED}，429），不得放行；启用后为 TURNSTILE，调用方返回 RISK_CHALLENGE_REQUIRED（带 challengeProvider），
     * 前端完成挑战后带令牌重试，经 {@link #verifyChallenge} 通过才放行；BLOCK 抛 {@code RISK_BLOCKED}（403，不透露命中原因）。
     * 见 docs/design-changes/iteration-2.md #72。
     *
     * <p>不要在持有数据库事务时调用：求值与判定记录（独立事务）各需一个连接，连接池紧张时求值超时会按 ALLOW 放行。
     * 每次业务尝试用新的 requestId（同一 requestId 原样返回首次结论，含 BLOCK 与降级的 ALLOW）。
     */
    RiskAssessment assess(RiskAssessRequest request);

    /**
     * 校验人机验证令牌（Cloudflare Turnstile，经 channel-open），通过后回写该 requestId 的 CHALLENGE 判定 challenge_passed。
     * 人机验证未启用（shop.channel.turnstile.enabled = false，默认）时恒返回 false（不回写），调用方按 {@link #assess} 的口径
     * 降级为“稍后再试”。令牌一次性；调用方在 CHALLENGE 且带令牌时调用，通过即放行本次请求（BLOCK 不受影响）。
     */
    boolean verifyChallenge(String requestId, String challengeToken, String ip);

    /** 人机验证的前端配置（provider 与公开站点 key；未启用时都为 null），web-buyer 站点设置下发。 */
    default ChallengeConfig challengeConfig() {
        return new ChallengeConfig(null, null);
    }

    /** @param provider TURNSTILE 或 null；@param siteKey 公开站点 key */
    record ChallengeConfig(String provider, String siteKey) {}

    /** 取合并身份键；paymentIdentity 由交易在 checkPaymentRisk 时传入。 */
    IdentityKeys identityKeys(Long buyerId, Long addressId, String deviceId, PaymentIdentity paymentIdentity);

    /** 退款风险分与滥用名单状态（调用方：售后）。迭代 2 恒返回 LOW、不在名单（售后与退款计数在迭代 3）。 */
    RefundRiskView refundRisk(long buyerId);

    /** rawValue 的格式见 {@link BlockType}；生效中（ACTIVE 且未到期）的黑名单命中返回 true。 */
    boolean isBlocked(BlockType type, String rawValue);

    enum RiskScene {
        SEND_OTP,
        SIGN_UP,
        SUBMIT_ORDER,
        CONFIRM_PAYMENT,
        ORDER_ADDRESS_CHANGE,
        CLAIM_COUPON,
        REDEEM_CODE,
        /** B2B 贸易站询盘（设计 22-B2B 贸易站 §5.2）；调用方 b2b，未登录按 IP 与邮箱计频。 */
        B2B_INQUIRY
    }

    enum RiskVerdict {
        ALLOW,
        CHALLENGE,
        BLOCK
    }

    /**
     * 黑名单类型与 rawValue 格式（规范化后取 HMAC 比对，见设计变更 #70）：
     * ACCOUNT = 买家 id；EMAIL_DOMAIN = 域名（或完整邮箱，取 @ 之后）；ADDRESS = {@code line1|line2|city|region|postalCode[|country]}；
     * DEVICE = 设备标识；IP = IPv4 / IPv6 字面量；CARD = {@code 类型:指纹哈希}（类型 CARD / WALLET / PAYPAL，同 PaymentIdentity）。
     */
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

    /**
     * @param retryAfterSeconds 频率规则触发时，触发规则的固定窗口还剩多少秒（取最长的一个，向上取整）；没有频率规则触发、或重放已落库的判定时为空
     *     （UAT E22，变更 iteration-5 #754）
     */
    record RiskAssessment(
            RiskVerdict verdict,
            List<String> reasonCodes,
            int score,
            String challengeProvider,
            Integer retryAfterSeconds) {

        public RiskAssessment(RiskVerdict verdict, List<String> reasonCodes, int score, String challengeProvider) {
            this(verdict, reasonCodes, score, challengeProvider, null);
        }
    }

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
