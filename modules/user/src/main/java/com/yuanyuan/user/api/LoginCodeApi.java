package com.yuanyuan.user.api;

import com.yuanyuan.user.api.AuthApi.SendOtpResult;

/** 给没有买家账号的登录方（商家后台，变更 iteration-5 #1065）用的邮箱验证码；冷却、风控、有效期与试错次数同买家登录。 */
public interface LoginCodeApi {

    /**
     * 邮件在后台发出，应答不等它，也不因 {@code registered} 而不同，免得被人试出哪些邮箱有账号。
     *
     * @param registered 邮箱有能登录的账号；false 时照样限次、照样返回挑战编号，但不发邮件：商家后台开放到公网后，谁都能调这个接口
     */
    SendOtpResult sendSellerCode(String email, String ip, String challengeToken, boolean registered);

    /** 通过后返回规范化的邮箱；错误码同买家验证码登录（AUTH_OTP_*）。 */
    String verifySellerCode(long challengeId, String email, String code);
}
