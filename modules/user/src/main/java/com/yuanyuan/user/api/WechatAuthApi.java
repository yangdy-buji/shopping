package com.yuanyuan.user.api;

/**
 * 微信登录（中国站设计 23 页 §5.9 第 2 条，变更 cn-#13、cn-#28）。向微信换码在接口模块（web-buyer）完成，这里只收换码结果
 * （openid、可空的 unionid；不收 session_key）。账号认 unionid（有时，记在 user_identity）或各端 openid（user_wechat_openid）。
 * 首次登录没有对应账号时要求绑定手机号，按手机号合并已有账号。本站点没开放微信登录时拒绝（AUTH_LOGIN_METHOD_DISABLED）。
 */
public interface WechatAuthApi {

    String LOGGED_IN = "LOGGED_IN";
    String PHONE_REQUIRED = "PHONE_REQUIRED";

    /** 找得到账号即登录；找不到返回 {@link #PHONE_REQUIRED} 与绑定令牌（10 分钟，绑定成功后作废）。 */
    WechatLoginResult login(WechatLoginCommand cmd);

    /**
     * 绑定手机号并登录：手机号由微信服务端换码得到（{@code phoneVerified}）或用短信验证码校验（{@code challengeId} + {@code code}，
     * 验证码用买家登录的发码接口发）。手机号已有账号则合并（该账号已绑定别的微信时拒绝，AUTH_WECHAT_ALREADY_BOUND），没有则注册。
     */
    AuthApi.BuyerLoginResult bindPhone(WechatBindPhoneCommand cmd);

    /** 已有账号用手机号与登录密码确认后绑定微信并登录（不发短信，限次与密码登录相同，cn-#129）；不注册新账号。 */
    AuthApi.BuyerLoginResult bindByPassword(WechatBindPasswordCommand cmd);

    /**
     * 已登录的买家在账户页绑定微信（cn-#129）；已绑同一个幂等返回，微信属于别的账号或账号已绑别的微信时拒绝（AUTH_WECHAT_ALREADY_BOUND）。
     * 须有 unionid（网站应用总会返回），否则各端对不上同一个微信。
     */
    void link(long userId, WechatLoginCommand cmd);

    /**
     * 该用户在某个微信端（AppID）下的 openid（C3-1c，cn-#31：微信支付 JSAPI 的付款人）；没登录过该端为空。openid 属于个人标识，不进日志。
     */
    java.util.Optional<String> openidOf(long userId, String appId);

    /**
     * 绑定令牌对应的 openid（cn-#156：小程序用手机号加密码登录、不绑定微信时，只作本次会话的付款人）。令牌不作废；过期或不是该 AppID 签发的拒绝
     * （AUTH_SOCIAL_BIND_EXPIRED），客户端重新 wx.login 取令牌。
     */
    String pendingOpenid(String bindToken, String appId);

    /**
     * @param app miniprogram / h5 / app / web（网站应用扫码，cn-#129）
     * @param appId 该端的微信 AppID
     * @param unionid 小程序未绑定开放平台时为空
     */
    record WechatLoginCommand(String app, String appId, String openid, String unionid, String ip, String userAgent) {
        @Override
        public String toString() {
            return "WechatLoginCommand[app=" + app + ", appId=" + appId + ", openid=***, unionid="
                    + (unionid == null ? "null" : "***") + "]";
        }
    }

    /** @param status {@link #LOGGED_IN}（login 非空）或 {@link #PHONE_REQUIRED}（bindToken 非空） */
    record WechatLoginResult(String status, AuthApi.BuyerLoginResult login, String bindToken) {
        @Override
        public String toString() {
            return "WechatLoginResult[status=" + status + "]";
        }
    }

    record WechatBindPasswordCommand(
            String bindToken, String phone, String password, String ip, String challengeToken) {
        @Override
        public String toString() {
            return "WechatBindPasswordCommand[phone=***]";
        }
    }

    /**
     * @param phoneVerified true：phone 来自微信服务端换码，不再校验验证码
     * @param challengeId 短信验证码挑战（phoneVerified 为 false 时必填）
     */
    /**
     * @param agreementAccepted 勾选了“同意用户协议与隐私政策、确认已年满十四周岁”（cn-#63）；站点要求时，手机号还没有账号（将新建）而没勾选的拒绝
     * @param channel 请求端（h5 / miniprogram / app），记入同意证据
     */
    record WechatBindPhoneCommand(
            String bindToken,
            String phone,
            boolean phoneVerified,
            Long challengeId,
            String code,
            String termsVersion,
            String privacyVersion,
            String ip,
            String userAgent,
            String challengeToken,
            Boolean agreementAccepted,
            String channel) {

        /** 不带注册同意（cn-#63 之前的构造器，保留）。 */
        public WechatBindPhoneCommand(
                String bindToken,
                String phone,
                boolean phoneVerified,
                Long challengeId,
                String code,
                String termsVersion,
                String privacyVersion,
                String ip,
                String userAgent,
                String challengeToken) {
            this(
                    bindToken,
                    phone,
                    phoneVerified,
                    challengeId,
                    code,
                    termsVersion,
                    privacyVersion,
                    ip,
                    userAgent,
                    challengeToken,
                    null,
                    null);
        }

        @Override
        public String toString() {
            return "WechatBindPhoneCommand[phoneVerified=" + phoneVerified + "]";
        }
    }
}
