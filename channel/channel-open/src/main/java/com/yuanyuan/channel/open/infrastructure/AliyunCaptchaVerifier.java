package com.yuanyuan.channel.open.infrastructure;

import com.yuanyuan.channel.open.api.HumanVerificationApi;
import com.yuanyuan.common.crypto.Hashes;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

/**
 * 阿里云验证码 2.0 服务端校验（VerifyIntelligentCaptcha，版本 2023-03-05，ACS3-HMAC-SHA256 签名；cn-#98）。
 * 令牌是浏览器 success 回调给的 captchaVerifyParam，原样转发。服务端错误与网络错误重试一次，仍不行按未通过处理
 * （同 Turnstile，不放行）：密码登录不受影响，短信发送另有条数上限。日志不含令牌、IP 与密钥。
 */
class AliyunCaptchaVerifier implements HumanVerificationApi {

    static final int MAX_TOKEN_LENGTH = 8192;
    private static final String ACTION = "VerifyIntelligentCaptcha";
    private static final String VERSION = "2023-03-05";
    private static final String ALGORITHM = "ACS3-HMAC-SHA256";
    private static final String FORM = "application/x-www-form-urlencoded";
    private static final Logger log = LoggerFactory.getLogger(AliyunCaptchaVerifier.class);

    private final AliyunCaptchaProperties props;
    private final boolean enabled;
    private final URI endpoint;
    private final Clock clock;
    private final RestClient http;

    AliyunCaptchaVerifier(AliyunCaptchaProperties props, Clock clock) {
        this.props = props;
        this.clock = clock;
        this.enabled = props.enabled()
                && !blank(props.prefix())
                && !blank(props.sceneId())
                && !blank(props.accessKeyId())
                && !blank(props.accessKeySecret());
        if (props.enabled() && !enabled) {
            log.warn("aliyun captcha enabled but prefix, scene-id or access key is missing;"
                    + " human verification stays off");
        }
        this.endpoint = URI.create(props.endpoint()).resolve("/");
        JdkClientHttpRequestFactory rf = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(props.connectTimeout())
                .build());
        rf.setReadTimeout(props.readTimeout());
        this.http = RestClient.builder().requestFactory(rf).build();
    }

    @Override
    public boolean enabled() {
        return enabled;
    }

    @Override
    public String provider() {
        return enabled ? ALIYUN_CAPTCHA : null;
    }

    @Override
    public String siteKey() {
        return enabled ? props.prefix() + ":" + props.sceneId() : null;
    }

    @Override
    public Verification verify(String token, String remoteIp) {
        if (!enabled) {
            return Verification.failed("disabled");
        }
        if (blank(token) || token.length() > MAX_TOKEN_LENGTH) {
            return Verification.failed("missing-input");
        }
        String form = "CaptchaVerifyParam=" + encode(token) + "&SceneId=" + encode(props.sceneId());
        for (int attempt = 1; ; attempt++) {
            try {
                return result(call(form));
            } catch (HttpClientErrorException e) {
                // 4xx 是配置或权限问题（密钥、未开通、欠费），重试没有意义
                log.error(
                        "aliyun captcha request refused: status={}",
                        e.getStatusCode().value());
                return Verification.failed("unavailable");
            } catch (RuntimeException e) {
                if (attempt >= 2) {
                    log.warn("aliyun captcha unavailable: {}", e.getClass().getSimpleName());
                    return Verification.failed("unavailable");
                }
            }
        }
    }

    private static Verification result(JsonNode body) {
        JsonNode result = body == null ? null : body.get("Result");
        if (result == null) {
            log.warn("aliyun captcha returned no result");
            return Verification.failed("unavailable");
        }
        String code = result.path("VerifyCode").asString("");
        boolean ok = result.path("VerifyResult").asBoolean(false);
        if (!ok) {
            log.info("aliyun captcha verification rejected: code={}", code);
        }
        return new Verification(ok, ok || code.isEmpty() ? List.of() : List.of(code));
    }

    private JsonNode call(String form) {
        Map<String, String> headers = new TreeMap<>();
        headers.put("content-type", FORM);
        headers.put("host", endpoint.getRawAuthority());
        headers.put("x-acs-action", ACTION);
        headers.put("x-acs-content-sha256", Hashes.sha256Hex(form));
        headers.put(
                "x-acs-date", clock.instant().truncatedTo(ChronoUnit.SECONDS).toString());
        headers.put("x-acs-signature-nonce", Hashes.randomToken(16));
        headers.put("x-acs-version", VERSION);
        String authorization = authorization(headers, form);
        return http.post()
                .uri(endpoint)
                .headers(h -> {
                    // Host 由 HTTP 客户端按地址填写，与签名用的值相同
                    headers.forEach((k, v) -> {
                        if (!"host".equals(k)) {
                            h.set(k, v);
                        }
                    });
                    h.set("Authorization", authorization);
                })
                .body(form.getBytes(StandardCharsets.UTF_8))
                .retrieve()
                .body(JsonNode.class);
    }

    /** 阿里云 V3 签名：headers 的键须为小写且有序。 */
    private String authorization(Map<String, String> headers, String form) {
        String signedHeaders = String.join(";", headers.keySet());
        String canonicalHeaders = headers.entrySet().stream()
                .map(e -> e.getKey() + ":" + e.getValue() + "\n")
                .collect(Collectors.joining());
        String canonical = String.join("\n", "POST", "/", "", canonicalHeaders, signedHeaders, Hashes.sha256Hex(form));
        String signature = Hashes.hmacSha256Hex(
                props.accessKeySecret().getBytes(StandardCharsets.UTF_8),
                ALGORITHM + "\n" + Hashes.sha256Hex(canonical));
        return ALGORITHM + " Credential=" + props.accessKeyId() + ",SignedHeaders=" + signedHeaders + ",Signature="
                + signature;
    }

    private static String encode(String v) {
        return URLEncoder.encode(v, StandardCharsets.UTF_8);
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
