package com.yuanyuan.web.buyer.auth;

import com.yuanyuan.user.api.AuthApi;
import org.springframework.stereotype.Component;

/** 微信扫码登录是否可用（cn-#129）：站点开放 wechat 且网站应用已配齐。站点设置（页面显示）与登录接口用同一份判定。 */
@Component
public class WechatWebLogin {

    private final AuthApi auth;
    private final WechatWebLoginClient client;

    WechatWebLogin(AuthApi auth, WechatWebLoginClient client) {
        this.auth = auth;
        this.client = client;
    }

    public boolean available() {
        return client.usable() && auth.loginMethods().contains("wechat");
    }
}
