package com.yuanyuan.user.api;

/**
 * 买家手机号注册与密码登录（中国站注册登录分离，cn-#97）。站点参数 {@code shop.auth.login-methods} 含 {@code password} 时开放，
 * 否则一律拒绝（AUTH_LOGIN_METHOD_DISABLED）；此时短信验证码登录（{@link AuthApi#sendPhoneOtp}）只给已注册的手机号发码、不再顺带注册。
 * 登录态由接口模块写入会话，同 {@link AuthApi}。
 */
public interface BuyerPasswordApi {

    /** 注册第一步：发短信验证码。手机号已注册时不发短信，拒绝（AUTH_PHONE_REGISTERED）。 */
    AuthApi.SendOtpResult sendRegisterOtp(AuthApi.SendPhoneOtpCommand cmd);

    /** 注册第二步：校验验证码并建账号（还没有密码），记录注册同意。 */
    AuthApi.BuyerLoginResult register(AuthApi.VerifyPhoneOtpCommand cmd);

    /**
     * 手机号 + 密码登录。未注册、没设过密码与密码错误统一返回 AUTH_PHONE_LOGIN_FAILED；同一手机号 15 分钟内错 10 次后暂停密码登录
     * （AUTH_PASSWORD_LOCKED，短信登录不受影响），同一 IP 15 分钟内错 50 次后限流。
     */
    AuthApi.BuyerLoginResult login(PasswordLoginCommand cmd);

    /** 忘记密码第一步：给已注册的手机号发短信验证码；未注册时不发短信，拒绝（AUTH_PHONE_NOT_REGISTERED）。 */
    AuthApi.SendOtpResult sendResetOtp(AuthApi.SendPhoneOtpCommand cmd);

    /** 忘记密码第二步：校验验证码、设新密码并登出其他设备；密码不合规时不消耗验证码。调用方随后建立新会话。 */
    AuthApi.BuyerLoginResult reset(ResetPasswordCommand cmd);

    PasswordStatus status(long userId);

    /**
     * 设置或修改密码，并登出其他设备。已有密码时须给对旧密码（AUTH_PASSWORD_INCORRECT）；还没有密码时不看旧密码，由接口层要求近期登录过。
     */
    void setPassword(SetPasswordCommand cmd);

    /**
     * @param available 本站开放密码登录且账号有手机号
     * @param passwordSet 已设过密码
     */
    record PasswordStatus(boolean available, boolean passwordSet) {}

    /** @param challengeToken 连续输错多次后要求的人机验证令牌，可空（cn-#98） */
    record PasswordLoginCommand(String phone, String password, String ip, String challengeToken) {

        public PasswordLoginCommand(String phone, String password, String ip) {
            this(phone, password, ip, null);
        }

        @Override
        public String toString() {
            return "PasswordLoginCommand[phone=***, password=***]";
        }
    }

    /** @param keepAuthSessionId 当前浏览器已有的设备登录记录（没有时为 0）：由建立新会话的一方轮换后吊销，这里删掉会让本次请求的会话失效 */
    record ResetPasswordCommand(
            long challengeId, String phone, String code, String newPassword, long keepAuthSessionId) {
        @Override
        public String toString() {
            return "ResetPasswordCommand[challengeId=" + challengeId + ", phone=***, password=***]";
        }
    }

    /**
     * @param recentlyAuthenticated 15 分钟内登录过；首次设密码的前提（否则 AUTH_REAUTH_REQUIRED）
     * @param keepAuthSessionId 当前设备登录记录，不登出
     */
    record SetPasswordCommand(
            long userId,
            String currentPassword,
            String newPassword,
            boolean recentlyAuthenticated,
            long keepAuthSessionId) {
        @Override
        public String toString() {
            return "SetPasswordCommand[userId=" + userId + ", password=***]";
        }
    }
}
