package com.yuanyuan.web.buyer.auth;

import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * 微信登录配置（shop.wechat.*，中国站 cn-#28）：三端各自的 AppID 与 AppSecret（密钥来自部署环境，不进仓库）；AppID 或密钥为空时该端不可用。
 * {@code api-base}、{@code authorize-base} 只在测试里指向本地桩。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(WechatConfiguration.WechatProperties.class)
class WechatConfiguration {

    @ConfigurationProperties("shop.wechat")
    record WechatProperties(String apiBase, String authorizeBase, App miniprogram, App h5, App app) {
        record App(String appId, String appSecret) {
            boolean enabled() {
                return appId != null && !appId.isBlank() && appSecret != null && !appSecret.isBlank();
            }

            @Override
            public String toString() {
                return "App[appId=" + appId + ", appSecret=***]";
            }
        }

        App of(String name) {
            App a = switch (name == null ? "" : name) {
                case "miniprogram" -> miniprogram;
                case "h5" -> h5;
                case "app" -> app;
                default -> null;
            };
            return a == null ? new App(null, null) : a;
        }

        String authorize() {
            return authorizeBase == null || authorizeBase.isBlank() ? "https://open.weixin.qq.com" : authorizeBase;
        }
    }

    @Bean
    WechatClient wechatClient(WechatProperties props, JsonMapper json, Clock clock) {
        JdkClientHttpRequestFactory rf = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build());
        rf.setReadTimeout(Duration.ofSeconds(5));
        String base =
                props.apiBase() == null || props.apiBase().isBlank() ? "https://api.weixin.qq.com" : props.apiBase();
        return new WechatClient(RestClient.builder().requestFactory(rf).build(), json, base, clock);
    }
}
