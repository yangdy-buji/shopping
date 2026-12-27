package com.yuanyuan.web.buyer.auth;

import com.yuanyuan.spi.runtime.credential.CredentialRefs;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** 微信扫码登录配置（shop.wechat-web-login.*，中国站 cn-#129）：开放平台“网站应用”的 AppID 与 AppSecret（只写凭证引用），配齐才可用。 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(WechatWebLoginConfiguration.WechatWebLoginProperties.class)
class WechatWebLoginConfiguration {

    /**
     * @param appSecretRef AppSecret 的凭证引用
     * @param apiBase 换码接口地址；空为正式地址，只在测试里指向本地桩
     * @param authorizeBase 扫码授权页地址；同上
     */
    @ConfigurationProperties("shop.wechat-web-login")
    record WechatWebLoginProperties(String appId, String appSecretRef, String apiBase, String authorizeBase) {}

    @Bean
    WechatWebLoginClient wechatWebLoginClient(
            WechatWebLoginProperties props, Environment env, JsonMapper json, Clock clock) {
        JdkClientHttpRequestFactory rf = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build());
        rf.setReadTimeout(Duration.ofSeconds(5));
        return new WechatWebLoginClient(
                new WechatClient(
                        RestClient.builder().requestFactory(rf).build(),
                        json,
                        orDefault(props.apiBase(), "https://api.weixin.qq.com"),
                        clock),
                props.appId(),
                new CredentialRefs(env::getProperty)
                        .resolve(props.appSecretRef())
                        .orElse(null),
                orDefault(props.authorizeBase(), "https://open.weixin.qq.com"));
    }

    private static String orDefault(String v, String fallback) {
        return v == null || v.isBlank() ? fallback : v.strip();
    }
}
