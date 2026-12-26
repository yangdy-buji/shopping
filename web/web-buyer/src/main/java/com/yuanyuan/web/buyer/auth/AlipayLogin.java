package com.yuanyuan.web.buyer.auth;

import com.yuanyuan.user.api.AuthApi;
import org.springframework.stereotype.Component;

/** 支付宝登录是否可用（cn-#122）：站点开放 alipay 且应用已配齐、开关已打开。站点设置（页面显示）与登录接口用同一份判定。 */
@Component
public class AlipayLogin {

    private final AuthApi auth;
    private final AlipayLoginClient client;

    AlipayLogin(AuthApi auth, AlipayLoginClient client) {
        this.auth = auth;
        this.client = client;
    }

    public boolean available() {
        return client.usable() && auth.loginMethods().contains("alipay");
    }
}
