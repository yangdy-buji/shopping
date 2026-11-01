package com.yuanyuan.web.buyer.auth;

import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * 社交登录配置（shop.oidc.google.*、shop.oidc.apple.*）。客户端 id 为空时该登录方式不启用，前端不显示按钮。
 * 密钥来自环境变量（AWS 阶段 Secrets Manager），不进仓库。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(OidcConfiguration.OidcProperties.class)
class OidcConfiguration {

    @ConfigurationProperties("shop.oidc")
    record OidcProperties(Provider google, Provider apple) {
        record Provider(
                String clientId,
                String clientSecret,
                String issuer,
                String authorizationEndpoint,
                String tokenEndpoint,
                String jwksUri,
                String teamId,
                String keyId,
                String privateKeyPem) {}
    }

    @Bean
    OidcClient oidcClient(Clock clock) {
        JdkClientHttpRequestFactory rf = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build());
        rf.setReadTimeout(Duration.ofSeconds(5));
        return new OidcClient(RestClient.builder().requestFactory(rf).build(), clock);
    }

    @Bean
    OidcProviders oidcProviders(OidcProperties props) {
        OidcProperties.Provider g = props.google() == null ? empty() : props.google();
        OidcProperties.Provider a = props.apple() == null ? empty() : props.apple();
        return new OidcProviders(Map.of(
                "google",
                new OidcProvider(
                        "GOOGLE",
                        g.clientId(),
                        g.clientSecret(),
                        or(g.issuer(), "https://accounts.google.com"),
                        or(g.authorizationEndpoint(), "https://accounts.google.com/o/oauth2/v2/auth"),
                        or(g.tokenEndpoint(), "https://oauth2.googleapis.com/token"),
                        or(g.jwksUri(), "https://www.googleapis.com/oauth2/v3/certs"),
                        "openid email profile",
                        false,
                        null,
                        null,
                        null),
                "apple",
                new OidcProvider(
                        "APPLE",
                        a.clientId(),
                        a.clientSecret(),
                        or(a.issuer(), "https://appleid.apple.com"),
                        or(a.authorizationEndpoint(), "https://appleid.apple.com/auth/authorize"),
                        or(a.tokenEndpoint(), "https://appleid.apple.com/auth/token"),
                        or(a.jwksUri(), "https://appleid.apple.com/auth/keys"),
                        "openid email name",
                        true,
                        a.teamId(),
                        a.keyId(),
                        a.privateKeyPem())));
    }

    private static OidcProperties.Provider empty() {
        return new OidcProperties.Provider(null, null, null, null, null, null, null, null, null);
    }

    private static String or(String v, String d) {
        return v == null || v.isBlank() ? d : v;
    }

    record OidcProviders(Map<String, OidcProvider> byPath) {
        OidcProvider get(String path) {
            return byPath.get(path);
        }
    }
}
