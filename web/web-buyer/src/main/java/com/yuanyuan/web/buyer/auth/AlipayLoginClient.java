package com.yuanyuan.web.buyer.auth;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Clock;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 支付宝网页授权登录的服务端接口（中国站 cn-#122）：拼授权页地址，用授权码经 {@code alipay.system.oauth.token} 换用户标识。公钥模式、RSA2，
 * 只用 JCA（接入包在独立类加载器里，接口模块不能依赖它）。
 *
 * <p>只取用户标识，不调用户信息接口；access_token 等令牌不保存、不返回、不记日志，日志只记支付宝的错误码。
 */
class AlipayLoginClient {

    /** 换码失败：接口报错、应答没有用户标识或验签不通过。{@link #getMessage()} 只含错误码。 */
    static class AlipayLoginException extends RuntimeException {
        AlipayLoginException(String reason) {
            super(reason);
        }
    }

    private static final Logger log = LoggerFactory.getLogger(AlipayLoginClient.class);
    private static final String METHOD = "alipay.system.oauth.token";
    private static final String NODE = "alipay_system_oauth_token_response";
    /** 公共参数 timestamp 固定北京时间，与站点业务日时区无关。 */
    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");

    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final RestClient http;
    private final JsonMapper json;
    private final Clock clock;
    private final String appId;
    private final String gateway;
    private final String authorizeUrl;
    private final PrivateKey appKey;
    private final PublicKey alipayKey;

    /** 开关关闭或缺参数时为不可用（{@link #usable()}）；密钥写错只告警并按不可用处理，不影响启动与其他登录方式。 */
    AlipayLoginClient(
            RestClient http,
            JsonMapper json,
            Clock clock,
            boolean enabled,
            String appId,
            String gateway,
            String authorizeUrl,
            String appPrivateKey,
            String alipayPublicKey) {
        this.http = http;
        this.json = json;
        this.clock = clock;
        this.appId = appId == null ? "" : appId.strip();
        this.gateway = gateway;
        this.authorizeUrl = authorizeUrl;
        this.appKey = enabled ? privateKey(appPrivateKey) : null;
        this.alipayKey = enabled ? publicKey(alipayPublicKey) : null;
        if (enabled && !usable()) {
            log.warn(
                    "alipay login is enabled but app id or keys are missing or malformed; the sign-in option is hidden");
        }
    }

    boolean usable() {
        return !appId.isEmpty() && appKey != null && alipayKey != null;
    }

    /** 授权页地址；{@code redirectUri} 须与支付宝应用里填的“授权回调地址”一致。 */
    String authorizationUrl(String redirectUri, String state) {
        return authorizeUrl + "?app_id=" + enc(appId) + "&scope=auth_user&redirect_uri=" + enc(redirectUri) + "&state="
                + enc(state);
    }

    /**
     * 授权码换用户标识：应用启用 openid 时应答给 open_id，否则给 user_id（2088 开头），支付宝只返回其中一个。
     * 成功应答没有 code 字段，所以一律先验签再取值。
     */
    String exchange(String authCode) {
        TreeMap<String, String> p = new TreeMap<>();
        p.put("app_id", appId);
        p.put("method", METHOD);
        p.put("format", "JSON");
        p.put("charset", "utf-8");
        p.put("sign_type", "RSA2");
        p.put("timestamp", ZonedDateTime.now(clock).withZoneSameInstant(BEIJING).format(TIMESTAMP));
        p.put("version", "1.0");
        p.put("grant_type", "authorization_code");
        p.put("code", authCode);
        p.put(
                "sign",
                sign(p.entrySet().stream()
                        .map(e -> e.getKey() + "=" + e.getValue())
                        .collect(Collectors.joining("&"))));
        String body;
        try {
            body = http.post()
                    // 支付宝按地址里的 charset 解码正文
                    .uri(URI.create(gateway + "?charset=utf-8"))
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form(p))
                    .retrieve()
                    .body(String.class);
        } catch (RestClientException e) {
            throw new AlipayLoginException(e.getClass().getSimpleName());
        }
        return subject(body == null ? "" : body);
    }

    private String subject(String body) {
        JsonNode root;
        try {
            root = json.readTree(body);
        } catch (RuntimeException e) {
            throw new AlipayLoginException("unreadable response");
        }
        JsonNode node = root == null ? null : root.get(NODE);
        if (node == null || !node.isObject()) {
            JsonNode error = root == null ? null : root.get("error_response");
            String code = error == null
                    ? ""
                    : error.path("sub_code").asString(error.path("code").asString(""));
            throw new AlipayLoginException(code.matches("[A-Za-z0-9._-]{1,64}") ? code : "no response node");
        }
        String raw = rawObject(body, NODE);
        if (raw == null || !verify(raw, root.path("sign").asString(""))) {
            throw new AlipayLoginException("bad signature");
        }
        // 取值用验过签的原文，不用整份应答：重名节点时两者可能不是同一个
        JsonNode signed = json.readTree(raw);
        String subject = signed.path("open_id").asString("");
        if (subject.isEmpty()) {
            subject = signed.path("user_id").asString("");
        }
        if (subject.isEmpty()) {
            String code = signed.path("sub_code").asString("");
            throw new AlipayLoginException(code.matches("[A-Za-z0-9._-]{1,64}") ? code : "no user id");
        }
        return subject;
    }

    /** 支付宝对节点原文签名，不能先解析再序列化：找到顶层键后按括号与字符串转义配对，返回对象原文；没有返回 null。 */
    static String rawObject(String body, String name) {
        String key = "\"" + name + "\"";
        int depth = 0;
        int start = -1;
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == '"') {
                if (start < 0 && depth == 1 && body.startsWith(key, i)) {
                    int j = skipSpace(body, i + key.length());
                    if (j < body.length() && body.charAt(j) == ':') {
                        j = skipSpace(body, j + 1);
                        if (j >= body.length() || body.charAt(j) != '{') {
                            return null;
                        }
                        start = j;
                        i = j;
                        depth++;
                        continue;
                    }
                }
                i = endOfString(body, i);
            } else if (c == '{' || c == '[') {
                depth++;
            } else if (c == '}' || c == ']') {
                depth--;
                if (start >= 0 && depth == 1) {
                    return body.substring(start, i + 1);
                }
            }
        }
        return null;
    }

    private static int skipSpace(String s, int from) {
        int i = from;
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
            i++;
        }
        return i;
    }

    /** 从开引号走到收引号的位置。 */
    private static int endOfString(String s, int from) {
        int i = from + 1;
        while (i < s.length() && s.charAt(i) != '"') {
            i += s.charAt(i) == '\\' ? 2 : 1;
        }
        return i;
    }

    private String sign(String content) {
        try {
            Signature s = Signature.getInstance("SHA256withRSA");
            s.initSign(appKey);
            s.update(content.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(s.sign());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("alipay sign failed", e);
        }
    }

    private boolean verify(String content, String signature) {
        if (signature.isBlank()) {
            return false;
        }
        try {
            Signature s = Signature.getInstance("SHA256withRSA");
            s.initVerify(alipayKey);
            s.update(content.getBytes(StandardCharsets.UTF_8));
            return s.verify(Base64.getDecoder().decode(signature));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return false;
        }
    }

    private static PrivateKey privateKey(String text) {
        try {
            byte[] der = der(text);
            return der == null ? null : KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return null;
        }
    }

    private static PublicKey publicKey(String text) {
        try {
            byte[] der = der(text);
            return der == null ? null : KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return null;
        }
    }

    /** 带或不带 PEM 头尾、多行或单行（字面量 {@code \n}）都接受，与支付宝支付接入包一致。 */
    private static byte[] der(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        return Base64.getDecoder()
                .decode(text.replaceAll("-----[A-Z ]+-----", "")
                        .replace("\\n", "")
                        .replaceAll("\\s", ""));
    }

    private static String form(Map<String, String> params) {
        return params.entrySet().stream()
                .map(e -> enc(e.getKey()) + "=" + enc(e.getValue()))
                .collect(Collectors.joining("&"));
    }

    private static String enc(String v) {
        return URLEncoder.encode(v, StandardCharsets.UTF_8);
    }
}
