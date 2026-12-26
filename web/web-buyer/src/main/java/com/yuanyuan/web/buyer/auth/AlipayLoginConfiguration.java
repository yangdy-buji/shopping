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

/**
 * 支付宝登录配置（shop.alipay-login.*，中国站 cn-#122）：与支付宝支付同一个应用、同一对密钥，密钥只写凭证引用。
 * 开关打开且 AppID 与两把密钥都配齐才可用；缺省关闭（支付宝后台还没填授权回调地址时打开，买家点了必失败）。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AlipayLoginConfiguration.AlipayLoginProperties.class)
class AlipayLoginConfiguration {

    static final String LIVE_GATEWAY = "https://openapi.alipay.com/gateway.do";
    static final String LIVE_AUTHORIZE = "https://openauth.alipay.com/oauth2/publicAppAuthorize.htm";
    static final String SANDBOX_AUTHORIZE = "https://openauth-sandbox.dl.alipaydev.com/oauth2/publicAppAuthorize.htm";

    /**
     * @param gatewayUrl 开放平台网关；空为正式网关
     * @param authorizeUrl 授权页；空时随网关取正式或沙箱
     * @param appPrivateKeyRef 应用私钥的凭证引用（PKCS#8）
     * @param alipayPublicKeyRef 支付宝公钥的凭证引用
     */
    @ConfigurationProperties("shop.alipay-login")
    record AlipayLoginProperties(
            boolean enabled,
            String appId,
            String gatewayUrl,
            String authorizeUrl,
            String appPrivateKeyRef,
            String alipayPublicKeyRef) {

        String gateway() {
            return blank(gatewayUrl) ? LIVE_GATEWAY : gatewayUrl.strip();
        }

        String authorize() {
            if (!blank(authorizeUrl)) {
                return authorizeUrl.strip();
            }
            return gateway().contains("alipaydev.com") ? SANDBOX_AUTHORIZE : LIVE_AUTHORIZE;
        }
    }

    @Bean
    AlipayLoginClient alipayLoginClient(AlipayLoginProperties props, Environment env, JsonMapper json, Clock clock) {
        JdkClientHttpRequestFactory rf = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build());
        rf.setReadTimeout(Duration.ofSeconds(5));
        CredentialRefs refs = new CredentialRefs(env::getProperty);
        return new AlipayLoginClient(
                RestClient.builder().requestFactory(rf).build(),
                json,
                clock,
                props.enabled(),
                props.appId(),
                props.gateway(),
                props.authorize(),
                refs.resolve(props.appPrivateKeyRef()).orElse(null),
                refs.resolve(props.alipayPublicKeyRef()).orElse(null));
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
