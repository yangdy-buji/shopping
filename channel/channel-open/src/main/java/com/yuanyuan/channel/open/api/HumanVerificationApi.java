package com.yuanyuan.channel.open.api;

import java.util.List;

/**
 * 人机验证（Cloudflare Turnstile，一期收尾 A6，设计变更 iteration-4 #300；中国站为阿里云验证码 2.0，cn-#98）。只被用户模块风控调用
 * （RiskApi.verifyChallenge；站点 key 经 RiskApi.challengeConfig 转给 web-buyer）。
 *
 * <p>站点 key 与开关为配置（shop.channel.turnstile.*、shop.channel.aliyun-captcha.*，每个站点只启用一家），默认关闭；关闭时 {@link #provider()} 为 null，风控 CHALLENGE 仍按
 * “稍后再试”处置（iteration-2 #72）。开发与测试用 Turnstile 官方测试 key（总是通过 / 总是失败），不连真实站点。
 */
public interface HumanVerificationApi {

    /** 风控 RiskAssessment.challengeProvider 的取值。 */
    String TURNSTILE = "TURNSTILE";

    /** 阿里云验证码 2.0（中国站，cn-#98）。 */
    String ALIYUN_CAPTCHA = "ALIYUN_CAPTCHA";

    boolean enabled();

    /** 启用时为 {@link #TURNSTILE} 或 {@link #ALIYUN_CAPTCHA}，关闭为 null。 */
    String provider();

    /** 前端渲染挑战组件用的站点 key（公开值）；阿里云为“身份标 prefix:场景 ID”。关闭时为 null。 */
    String siteKey();

    /**
     * 服务端校验令牌。令牌一次性、短时有效，由服务商保证不可重放；未启用、令牌为空或超长、
     * 渠道不可用一律返回 success = false（不放行）。
     *
     * @param remoteIp 买家 IP（可空）
     */
    Verification verify(String token, String remoteIp);

    /** @param errorCodes 服务商的错误码，或本地原因 disabled / missing-input / unavailable */
    record Verification(boolean success, List<String> errorCodes) {

        public static Verification failed(String reason) {
            return new Verification(false, List.of(reason));
        }
    }
}
