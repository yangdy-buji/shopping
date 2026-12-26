package com.yuanyuan.user.api;

/**
 * 支付宝登录（中国站设计 23 页 §5.9，变更 cn-#122）。向支付宝换码在接口模块（web-buyer）完成，这里只收换码得到的用户标识
 * （{@code subject}：应用启用 openid 时是 open_id，否则是 user_id），记在 user_identity 的 ALIPAY。首次登录没有对应账号时要求绑定手机号，
 * 按手机号合并已有账号，同一手机号只有一个账号。本站点没开放支付宝登录时拒绝（AUTH_LOGIN_METHOD_DISABLED）。
 */
public interface AlipayAuthApi {

    String LOGGED_IN = "LOGGED_IN";
    String PHONE_REQUIRED = "PHONE_REQUIRED";

    /** 找得到账号即登录；找不到返回 {@link #PHONE_REQUIRED} 与绑定令牌（10 分钟，绑定成功后作废）。 */
    AlipayLoginResult login(String subject);

    /**
     * 首次登录绑定手机号并登录，两种方式证明手机号是本人的：短信验证码（{@code challengeId} + {@code code}，手机号没有账号则注册），
     * 或已有账号的登录密码（{@code password}，不发短信，限次与密码登录相同）。账号已绑定别的支付宝时拒绝（AUTH_ALIPAY_ALREADY_BOUND）。
     */
    AuthApi.BuyerLoginResult bindPhone(AlipayBindPhoneCommand cmd);

    /** 已登录的买家在账户页绑定支付宝；已绑同一个幂等返回，支付宝属于别的账号或账号已绑别的支付宝时拒绝（AUTH_ALIPAY_ALREADY_BOUND）。 */
    void link(long userId, String subject);

    /** @param status {@link #LOGGED_IN}（login 非空）或 {@link #PHONE_REQUIRED}（bindToken 非空） */
    record AlipayLoginResult(String status, AuthApi.BuyerLoginResult login, String bindToken) {
        @Override
        public String toString() {
            return "AlipayLoginResult[status=" + status + "]";
        }
    }

    /**
     * @param password 非空时按已有账号的登录密码确认，不看验证码
     * @param agreementAccepted 勾选了“同意用户协议与隐私政策、确认已年满十四周岁”（cn-#63）；手机号还没有账号（将新建）时站点要求勾选
     * @param channel 请求端（web / h5），记入同意证据
     */
    record AlipayBindPhoneCommand(
            String bindToken,
            String phone,
            Long challengeId,
            String code,
            String password,
            String termsVersion,
            String privacyVersion,
            String ip,
            String userAgent,
            String challengeToken,
            Boolean agreementAccepted,
            String channel) {
        @Override
        public String toString() {
            return "AlipayBindPhoneCommand[byPassword=" + (password != null && !password.isBlank()) + "]";
        }
    }
}
