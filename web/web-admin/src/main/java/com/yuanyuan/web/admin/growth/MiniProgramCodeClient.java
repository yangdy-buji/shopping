package com.yuanyuan.web.admin.growth;

import com.yuanyuan.common.BizException;
import com.yuanyuan.growth.api.GrowthError;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 取小程序码（cn-#168）：{@code wxa/getwxacodeunlimit}，凭据用 {@code cgi-bin/stable_token}（与登录、发货信息上传互不作废）。
 * 用的是小程序登录同一组 AppID 与密钥。调用很少（运营点开才取），凭据不缓存。日志只记 errcode。
 */
@Component
class MiniProgramCodeClient {

    private static final Logger log = LoggerFactory.getLogger(MiniProgramCodeClient.class);

    private final RestClient http;
    private final JsonMapper json;
    private final String base;
    private final String appId;
    private final String appSecret;

    @Autowired
    MiniProgramCodeClient(
            JsonMapper json,
            @Value("${shop.wechat.api-base:}") String apiBase,
            @Value("${shop.wechat.miniprogram.app-id:}") String appId,
            @Value("${shop.wechat.miniprogram.app-secret:}") String appSecret) {
        JdkClientHttpRequestFactory rf = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build());
        rf.setReadTimeout(Duration.ofSeconds(10));
        this.http = RestClient.builder().requestFactory(rf).build();
        this.json = json;
        this.base = apiBase.isBlank() ? "https://api.weixin.qq.com" : apiBase.replaceAll("/+$", "");
        this.appId = appId;
        this.appSecret = appSecret;
    }

    /**
     * @param scene 最多 32 个字符，小程序页面从 {@code options.scene} 取
     * @param page 不带开头的 /；不校验页面是否已发布，发布前也能取码
     * @param envVersion release 正式版 / trial 体验版 / develop 开发版
     * @return 图片内容（微信返回 JPEG）
     */
    byte[] unlimited(String scene, String page, String envVersion) {
        if (appId.isBlank() || appSecret.isBlank()) {
            throw unavailable();
        }
        try {
            JsonNode token = json.readTree(post(
                    "/cgi-bin/stable_token",
                    Map.of("grant_type", "client_credential", "appid", appId, "secret", appSecret)));
            String accessToken = token.path("access_token").asString("");
            if (accessToken.isEmpty()) {
                log.warn("小程序码：取凭据失败 errcode={}", token.path("errcode").asInt(-2));
                throw unavailable();
            }
            byte[] body = post(
                    "/wxa/getwxacodeunlimit?access_token=" + URLEncoder.encode(accessToken, StandardCharsets.UTF_8),
                    Map.of("scene", scene, "page", page, "check_path", false, "env_version", envVersion, "width", 430));
            // 出错时 HTTP 仍是 200，正文是带 errcode 的 JSON
            if (body == null || body.length == 0 || body[0] == '{') {
                log.warn(
                        "小程序码：微信返回 errcode={}",
                        body == null || body.length == 0
                                ? -2
                                : json.readTree(body).path("errcode").asInt(-2));
                throw unavailable();
            }
            return body;
        } catch (RestClientException e) {
            // 异常信息里有带凭据的地址，不能记
            log.warn("小程序码：微信接口不可达（{}）", e.getClass().getSimpleName());
            throw unavailable();
        }
    }

    private byte[] post(String pathAndQuery, Map<String, ?> body) {
        return http.post()
                .uri(URI.create(base + pathAndQuery))
                .contentType(MediaType.APPLICATION_JSON)
                .body(json.writeValueAsString(body))
                .retrieve()
                .body(byte[].class);
    }

    private static BizException unavailable() {
        return new BizException(GrowthError.GRW_GROUP_SALE_QR_UNAVAILABLE);
    }
}
