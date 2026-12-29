package com.yuanyuan.user.api;

import com.yuanyuan.user.api.AuthApi.SendOtpResult;

/** 给没有买家账号的登录方（商家后台，变更 iteration-5 #1065）用的邮箱验证码；冷却、风控、有效期与试错次数同买家登录。 */
public interface LoginCodeApi {

    /** 不查邮箱是否登记，一律发码，避免被人试出哪些邮箱有账号。 */
    SendOtpResult sendSellerCode(String email, String ip, String challengeToken);

    /** 通过后返回规范化的邮箱；错误码同买家验证码登录（AUTH_OTP_*）。 */
    String verifySellerCode(long challengeId, String email, String code);
}
