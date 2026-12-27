package com.yuanyuan.web.buyer.auth;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * 微信开放平台“网站应用”（cn-#129）：拼扫码授权页地址、用 code 换身份。换码接口与公众号网页授权相同（{@link WechatClient#oauth}），
 * 但接口地址单独配置：测试站的小程序走模拟服务时，网站扫码仍可以接真实微信。
 */
class WechatWebLoginClient {

    private final WechatClient wechat;
    private final String appId;
    private final String appSecret;
    private final String authorizeBase;

    WechatWebLoginClient(WechatClient wechat, String appId, String appSecret, String authorizeBase) {
        this.wechat = wechat;
        this.appId = appId == null ? "" : appId.strip();
        this.appSecret = appSecret == null ? "" : appSecret.strip();
        this.authorizeBase = authorizeBase;
    }

    boolean usable() {
        return !appId.isEmpty() && !appSecret.isEmpty();
    }

    String appId() {
        return appId;
    }

    String authorizationUrl(String redirectUri, String state) {
        return authorizeBase + "/connect/qrconnect?appid=" + enc(appId) + "&redirect_uri=" + enc(redirectUri)
                + "&response_type=code&scope=snsapi_login&state=" + enc(state) + "#wechat_redirect";
    }

    WechatClient.Identity exchange(String code) {
        return wechat.oauth(appId, appSecret, code);
    }

    private static String enc(String v) {
        return URLEncoder.encode(v, StandardCharsets.UTF_8);
    }
}
