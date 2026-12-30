package com.yuanyuan.user.api;

/**
 * 中国站测试账号（cn-#157）：给小程序审核员等用手机号加密码登录，号码在没有分配给运营商的 142 号段，收不到短信。只由一次性命令角色
 * {@code test-account}（{@code scripts/cn/test-account.sh}）调用，不开放接口。
 */
public interface TestAccountApi {

    /** @param created 新建为 true；账号已存在、只重设密码时为 false */
    record Saved(long userId, boolean created) {}

    /**
     * 新建测试账号并设密码；已存在时重设密码并登出它的所有设备。
     *
     * @throws IllegalArgumentException 号码不在 142 号段，或不是中国站
     * @throws com.yuanyuan.common.BizException 密码不符合强度规则、没受邀或账号已停用
     */
    Saved save(String phone, String password, String termsVersion, String privacyVersion);
}
