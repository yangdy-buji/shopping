package com.yuanyuan.channel.open.infrastructure;

import com.yuanyuan.channel.open.api.HumanVerificationApi;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

/**
 * Cloudflare Turnstile siteverify（POST form：secret、response、remoteip；超时连接 2 秒、读取 3 秒）。
 * 密钥只在本模块读取；日志不含令牌与 IP。
 */
class TurnstileVerifier implements HumanVerificationApi {

    static final int MAX_TOKEN_LENGTH = 2048;
    private static final Logger log = LoggerFactory.getLogger(TurnstileVerifier.class);

    private final boolean enabled;
    private final String siteKey;
    private final String secretKey;
    private final RestClient http;

    TurnstileVerifier(boolean enabled, String siteKey, String secretKey, String verifyUrl) {
        this(enabled, siteKey, secretKey, verifyUrl, Duration.ofSeconds(2), Duration.ofSeconds(3));
    }

    TurnstileVerifier(
            boolean enabled,
            String siteKey,
            String secretKey,
            String verifyUrl,
            Duration connectTimeout,
            Duration readTimeout) {
        this.enabled = enabled && !blank(siteKey) && !blank(secretKey);
        if (enabled && !this.enabled) {
            log.warn("turnstile enabled but site-key or secret-key is missing; human verification stays off");
        }
        this.siteKey = siteKey;
        this.secretKey = secretKey;
        JdkClientHttpRequestFactory rf = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(connectTimeout).build());
        rf.setReadTimeout(readTimeout);
        this.http = RestClient.builder().baseUrl(verifyUrl).requestFactory(rf).build();
    }

    @Override
    public boolean enabled() {
        return enabled;
    }

    @Override
    public String provider() {
        return enabled ? TURNSTILE : null;
    }

    @Override
    public String siteKey() {
        return enabled ? siteKey : null;
    }

    @Override
    public Verification verify(String token, String remoteIp) {
        if (!enabled) {
            return Verification.failed("disabled");
        }
        if (blank(token) || token.length() > MAX_TOKEN_LENGTH) {
            return Verification.failed("missing-input");
        }
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("secret", secretKey);
        form.add("response", token);
        if (!blank(remoteIp)) {
            form.add("remoteip", remoteIp);
        }
        try {
            JsonNode body = http.post()
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .body(JsonNode.class);
            if (body == null) {
                return Verification.failed("unavailable");
            }
            List<String> codes = new ArrayList<>();
            JsonNode errors = body.get("error-codes");
            if (errors != null && errors.isArray()) {
                errors.forEach(n -> codes.add(n.asString()));
            }
            boolean ok = body.path("success").asBoolean(false);
            if (!ok) {
                log.info("turnstile verification rejected: codes={}", codes);
            }
            return new Verification(ok, List.copyOf(codes));
        } catch (RuntimeException e) {
            log.warn("turnstile siteverify unavailable: {}", e.getClass().getSimpleName());
            return Verification.failed("unavailable");
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
