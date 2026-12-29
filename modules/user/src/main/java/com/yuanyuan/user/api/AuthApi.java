package com.yuanyuan.user.api;

import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * 认证（用户、商家与权限“邮箱验证码一步登录或注册”；API 与鉴权规范 §7、§8）。
 * 登录态由接口模块写入服务端会话；本接口只做身份校验、注册、设备登录记录与会话吊销。
 */
public interface AuthApi {

    // ---------- 买家：邮箱验证码 ----------

    /** 同一邮箱 60 秒冷却、同一 IP 每小时 20 次；验证码 10 分钟有效、最多试 5 次。 */
    SendOtpResult sendOtp(SendOtpCommand cmd);

    /** 校验通过即登录；邮箱未注册则同时注册，并记录条款、隐私政策与营销邮件的同意。 */
    BuyerLoginResult verifyOtp(VerifyOtpCommand cmd);

    // ---------- 买家：手机号验证码（中国站 cn-#12、cn-#27） ----------

    /** 规则同邮箱验证码（冷却、风控、有效期、试错次数）；本站点没开放手机号登录时拒绝（AUTH_LOGIN_METHOD_DISABLED）。 */
    SendOtpResult sendPhoneOtp(SendPhoneOtpCommand cmd);

    /** 校验通过即登录；手机号未注册则同时注册（账号只有手机号），记录条款与隐私政策同意。开放密码登录的站点不顺带注册（AUTH_PHONE_NOT_REGISTERED，cn-#97）。 */
    BuyerLoginResult verifyPhoneOtp(VerifyPhoneOtpCommand cmd);

    /**
     * 本站点开放的买家登录方式（站点参数 shop.auth.login-methods：email-otp、phone-otp、password、google、apple、wechat、alipay、passkey），站点设置接口原样下发；
     * 接口执行用同一份判定。
     */
    default List<String> loginMethods() {
        return List.of("email-otp", "google", "apple");
    }

    // ---------- 买家：Google / Apple ----------

    /** 身份已由接口模块按 OIDC 校验（签名、iss、aud、nonce）；同邮箱已有账号时返回 BIND_REQUIRED 并向该邮箱发验证码。 */
    SocialLoginResult socialLogin(SocialLoginCommand cmd);

    BuyerLoginResult confirmSocialBind(long challengeId, String code, String bindToken);

    /** 已绑定的社交登录（买家端 #19；变更 iteration-5 #333）：提供方与绑定时间，不返回提供方的用户标识。 */
    default java.util.List<SocialIdentityView> listSocialIdentities(long userId) {
        return java.util.List.of();
    }

    /**
     * 解绑：邮箱验证码恒可登录，所以解绑后不会失去登录方式；只删这一条，发安全提醒邮件。没有绑定时幂等返回。
     *
     * @param provider GOOGLE / APPLE / ALIPAY
     */
    void unbindSocial(long userId, String provider);

    record SocialIdentityView(String provider, java.time.Instant boundAt) {}

    // ---------- 设备登录记录与会话 ----------

    /** 登录成功、会话 id 轮换后调用；买家新设备登录会发提醒邮件（带“不是我”一键登出链接）。 */
    LoginRecord recordLogin(RecordLoginCommand cmd);

    List<SessionView> listSessions(String accountType, long accountId, String currentSessionId);

    void revokeSession(String accountType, long accountId, long authSessionId);

    /** “不是我”：邮件链接打开买家站确认页，页面 POST 令牌；令牌一次性。返回是否找到并登出。 */
    boolean revokeByToken(String token);

    void revokeAll(String accountType, long accountId);

    /** 除指定设备登录记录外全部登出（员工自助改密后调用：其他设备下线，当前会话保留）。 */
    void revokeOtherSessions(String accountType, long accountId, long keepAuthSessionId);

    /**
     * 买家会话复核（设计 AuthApi.refresh 的等价物：一期是服务端会话，没有刷新令牌，变更 iteration-5 #701）。
     * 账号仍可登录（同 ensureCanLogin）时返回当前显示名；已封禁、注销或不存在时吊销该买家全部会话并返回空。
     * 调用方：web-buyer 的会话复核拦截器（节流）与 GET /auth/session。
     */
    java.util.Optional<String> refreshBuyerSession(long userId);

    // ---------- 员工 ----------

    AdminLoginResult adminLogin(AdminLoginCommand cmd);

    AdminLoginResult enrollAdminMfa(String enrollToken, String totp);

    void changeAdminPassword(long accountId, String currentPassword, String newPassword);

    /**
     * 应急账号登录的设备登录记录（变更 5-#785，规格 §7.8）：代替 {@link #recordLogin}，在同一事务内写 auth_session 与审计
     * {@code system:break-glass:login}，并给 {@code shop.auth.break-glass.notify} 的邮箱发通知（提交后发送）。
     * 自行复核账号仍是应急账号且开关开启，否则按登录失败（{@code AUTH_LOGIN_FAILED}）。
     */
    LoginRecord recordBreakGlassLogin(RecordLoginCommand cmd);

    // ---------- 命令与结果 ----------

    /** @param challengeToken 风控 CHALLENGE 后前端完成人机验证得到的令牌（可空；变更 iteration-4 #300） */
    record SendOtpCommand(String email, String ip, String deviceId, String challengeToken) {
        public SendOtpCommand(String email, String ip, String deviceId) {
            this(email, ip, deviceId, null);
        }
    }

    record SendOtpResult(long challengeId, int cooldownSeconds) {}

    record VerifyOtpCommand(
            long challengeId,
            String email,
            String code,
            String termsVersion,
            String privacyVersion,
            boolean marketingEmailOptIn,
            String ip,
            String userAgent,
            String challengeToken) {

        public VerifyOtpCommand(
                long challengeId,
                String email,
                String code,
                String termsVersion,
                String privacyVersion,
                boolean marketingEmailOptIn,
                String ip,
                String userAgent) {
            this(challengeId, email, code, termsVersion, privacyVersion, marketingEmailOptIn, ip, userAgent, null);
        }
    }

    record BuyerLoginResult(long userId, String displayName, boolean newlyRegistered) {}

    /**
     * @param phone 买家输入的手机号（中国站可不带 +86，服务端规范成 E.164）
     * @param wechatBind 用于微信登录首次绑定手机号：未注册的手机号也发码（绑定时建账号，cn-#28）；普通登录在注册与登录分开的站点不发（cn-#97）
     */
    record SendPhoneOtpCommand(String phone, String ip, String deviceId, String challengeToken, boolean wechatBind) {
        public SendPhoneOtpCommand(String phone, String ip, String deviceId, String challengeToken) {
            this(phone, ip, deviceId, challengeToken, false);
        }

        @Override
        public String toString() {
            return "SendPhoneOtpCommand[phone=***]";
        }
    }

    /**
     * @param agreementAccepted 买家勾选了“同意用户协议与隐私政策、确认已年满十四周岁”（cn-#63）；站点要求时，新注册没勾选拒绝
     * @param channel 请求端（web / h5 / miniprogram / app），记入同意证据
     */
    record VerifyPhoneOtpCommand(
            long challengeId,
            String phone,
            String code,
            String termsVersion,
            String privacyVersion,
            String ip,
            String userAgent,
            String challengeToken,
            Boolean agreementAccepted,
            String channel) {

        /** 不带注册同意（cn-#63 之前的构造器，保留）。 */
        public VerifyPhoneOtpCommand(
                long challengeId,
                String phone,
                String code,
                String termsVersion,
                String privacyVersion,
                String ip,
                String userAgent,
                String challengeToken) {
            this(challengeId, phone, code, termsVersion, privacyVersion, ip, userAgent, challengeToken, null, null);
        }

        @Override
        public String toString() {
            return "VerifyPhoneOtpCommand[challengeId=" + challengeId + ", phone=***]";
        }
    }

    /** @param provider GOOGLE / APPLE */
    record SocialLoginCommand(
            String provider,
            String subject,
            String email,
            boolean emailVerified,
            String termsVersion,
            String privacyVersion,
            String ip,
            String userAgent) {}

    /**
     * @param status LOGGED_IN / BIND_REQUIRED
     * @param maskedEmail BIND_REQUIRED 时展示给买家的掩码邮箱
     */
    record SocialLoginResult(
            String status, BuyerLoginResult login, Long challengeId, String bindToken, String maskedEmail) {}

    record RecordLoginCommand(
            String accountType,
            long accountId,
            String sessionId,
            String deviceId,
            String userAgent,
            String ip,
            Instant absoluteExpiresAt,
            boolean firstLogin) {}

    record LoginRecord(long authSessionId, boolean newDevice) {}

    record SessionView(long sessionId, String deviceLabel, String ipRegion, Instant createdAt, boolean current) {}

    record AdminLoginCommand(String email, String password, String totp, String ip) {}

    /**
     * @param status LOGGED_IN / MFA_ENROLL_REQUIRED
     * @param otpauthUri 绑定 TOTP 时展示为二维码
     * @param breakGlass 应急登录（PASSPORT 模式、开关开启、{@code break_glass=1}）：会话绝对 2 小时，须经
     *     {@link #recordBreakGlassLogin} 记录；LOCAL 模式下恒为 false
     */
    record AdminLoginResult(
            String status,
            Long accountId,
            String name,
            Set<String> permissions,
            boolean mustChangePassword,
            String enrollToken,
            String otpauthUri,
            String totpSecret,
            boolean breakGlass) {}
}
