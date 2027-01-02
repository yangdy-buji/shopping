package com.yuanyuan.user.api;

import java.time.Instant;
import java.util.List;

/**
 * 通行密钥登录（页面上叫“指纹 / 面容登录”，中国站 cn-#152）。只给已有手机号的账号开通，不能用来注册。
 *
 * <ul>
 *   <li>登录：{@link #loginOptions} 发挑战 → 设备签名 → {@link #login}；不需要先输手机号，也不返回账号是否存在。
 *   <li>开通与删除：先 {@link #sendCode}、{@link #confirmCode} 用短信验证码确认是本人，之后 10 分钟内在同一登录会话里有效。
 * </ul>
 *
 * 指纹、面容数据不离开买家的设备，平台只存公钥。
 */
public interface PasskeyApi {

    /** 本站开放且域名配置满足浏览器要求；站点设置（页面显示）与接口执行同一份判定。 */
    boolean available();

    // ---------- 登录 ----------

    /** @param browserKey 只存在发起登录的浏览器里的随机值（HttpOnly Cookie）：别人的登录结果不能塞进这个浏览器 */
    LoginOptions loginOptions(String browserKey, String ip);

    /** 失败一律 AUTH_PASSKEY_FAILED；挑战过期、已用过或不是这个浏览器发起的为 AUTH_PASSKEY_EXPIRED。 */
    AuthApi.BuyerLoginResult login(LoginCommand cmd);

    // ---------- 开通与管理（已登录） ----------

    PasskeyList list(long userId);

    /** 给账号手机号发短信验证码（独立用途，不能拿去登录、改密码或查看凭证）。 */
    CodeSent sendCode(long userId, String ip, String deviceId, String challengeToken);

    void confirmCode(long userId, long authSessionId, long challengeId, String code);

    /** 没有先确认短信验证码时 AUTH_PASSKEY_VERIFY_REQUIRED。 */
    RegistrationOptions registrationOptions(long userId, long authSessionId);

    PasskeyItem register(RegisterCommand cmd);

    /** 只能删除自己的；没有先确认短信验证码时 AUTH_PASSKEY_VERIFY_REQUIRED。 */
    void remove(long userId, long authSessionId, long passkeyId);

    // ---------- 命令与结果 ----------

    record LoginOptions(byte[] challenge, String rpId, int timeoutSeconds) {}

    record LoginCommand(
            String browserKey,
            byte[] credentialId,
            byte[] userHandle,
            byte[] clientDataJson,
            byte[] authenticatorData,
            byte[] signature) {
        @Override
        public String toString() {
            return "LoginCommand[***]";
        }
    }

    /** @param credentialId 设备凭证 id（不是密钥）：页面用它和浏览器里记下的比对，认出哪一台是本机 */
    record PasskeyItem(long id, String label, Instant createdAt, Instant lastUsedAt, byte[] credentialId) {}

    /** @param available 本站开放且账号有手机号 */
    record PasskeyList(boolean available, int limit, List<PasskeyItem> items) {}

    record CodeSent(long challengeId, String maskedPhone, int cooldownSeconds) {}

    /** @param algorithms COSE 算法编号，按优先顺序 */
    record RegistrationOptions(
            byte[] challenge,
            String rpId,
            String rpName,
            byte[] userHandle,
            String accountName,
            List<Integer> algorithms,
            List<Existing> exclude,
            int timeoutSeconds) {}

    /** 账号已开通的凭证：设备据此避免重复开通。 */
    record Existing(byte[] credentialId, List<String> transports) {}

    record RegisterCommand(
            long userId,
            long authSessionId,
            byte[] clientDataJson,
            byte[] attestationObject,
            List<String> transports,
            String userAgent) {}
}
