package com.yuanyuan.plugin.paymentalipay;

import com.yuanyuan.pluginkit.RsaSha256;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * 支付宝开放平台经典网关的签名与验签（官方「自行实现签名」「自行实现验签」，公钥模式、RSA2）。只用 JCA，不依赖支付宝 SDK。
 *
 * <ul>
 *   <li>请求待签串：除 {@code sign} 外、值非空的参数按名 ASCII 升序，{@code k=v} 用 {@code &} 连接，值不做 URL 编码；SHA256withRSA（应用私钥，PKCS#8，
 *       可带或不带 PEM 头），Base64
 *   <li>同步应答：验签内容是应答 JSON 中 {@code xxx_response}（或 {@code error_response}）节点的原文（逐字截取，不重新序列化），签名在同级 {@code sign}
 *   <li>异步通知：除 {@code sign}、{@code sign_type} 外的参数（已 URL 解码）按同样规则拼串，用支付宝公钥验签
 * </ul>
 * 密钥与明文都不进日志与异常消息。
 */
final class AlipayCrypto {

    private AlipayCrypto() {}

    static PrivateKey privateKey(String pem) {
        return RsaSha256.privateKey(pem, "alipay app private key is not a PKCS#8 RSA key");
    }

    static PublicKey publicKey(String pem) {
        return RsaSha256.publicKey(pem, "alipay public key is not an X.509 RSA key");
    }

    static String sign(PrivateKey key, String content) {
        return RsaSha256.sign(key, content);
    }

    static boolean verify(PublicKey key, String content, String signatureBase64) {
        return RsaSha256.verify(key, content, signatureBase64);
    }

    /** 待签串：排除 {@code exclude} 中的参数与空值，按名升序。 */
    static String signContent(Map<String, String> params, Set<String> exclude) {
        return new TreeMap<>(params)
                .entrySet().stream()
                        .filter(e -> !exclude.contains(e.getKey()))
                        .filter(e -> e.getValue() != null && !e.getValue().isEmpty())
                        .map(e -> e.getKey() + "=" + e.getValue())
                        .collect(Collectors.joining("&"));
    }

    /** application/x-www-form-urlencoded（UTF-8），空值不发。 */
    static String form(Map<String, String> params) {
        return params.entrySet().stream()
                .filter(e -> e.getValue() != null && !e.getValue().isEmpty())
                .map(e -> enc(e.getKey()) + "=" + enc(e.getValue()))
                .collect(Collectors.joining("&"));
    }

    static String enc(String v) {
        return URLEncoder.encode(v, StandardCharsets.UTF_8);
    }

    /**
     * 解析表单请求体：先按字节取出参数（只含 ASCII 的百分号编码串），再按通知里的 {@code charset}（缺省 UTF-8）解码；同名参数取第一个。
     */
    static Map<String, String> parseForm(byte[] body) {
        String raw = new String(body, StandardCharsets.ISO_8859_1);
        Map<String, String> encoded = new LinkedHashMap<>();
        for (String pair : raw.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int i = pair.indexOf('=');
            String k = i < 0 ? pair : pair.substring(0, i);
            String v = i < 0 ? "" : pair.substring(i + 1);
            encoded.putIfAbsent(k, v);
        }
        Charset cs = charset(encoded.get("charset"));
        Map<String, String> out = new LinkedHashMap<>();
        encoded.forEach((k, v) -> out.put(URLDecoder.decode(k, cs), URLDecoder.decode(v, cs)));
        return out;
    }

    private static Charset charset(String name) {
        if (name == null || name.isBlank()) {
            return StandardCharsets.UTF_8;
        }
        try {
            return Charset.forName(name.trim());
        } catch (RuntimeException e) {
            return StandardCharsets.UTF_8;
        }
    }

    /**
     * 截取应答 JSON 里某个顶层字段的值原文（对象或字符串）：找到 {@code "name"} 键后按括号与字符串转义配对，返回值的原文；没有该字段返回 null。
     * 支付宝对节点原文签名，所以不能先解析再序列化。
     */
    static String rawField(String json, String name) {
        String key = "\"" + name + "\"";
        int depth = 0;
        boolean inString = false;
        for (int i = 0; i < json.length(); i++) {
            char c = json.charAt(i);
            if (inString) {
                if (c == '\\') {
                    i++;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '{' || c == '[') {
                depth++;
            } else if (c == '}' || c == ']') {
                depth--;
            } else if (c == '"') {
                if (depth == 1 && json.startsWith(key, i)) {
                    int j = i + key.length();
                    while (j < json.length() && Character.isWhitespace(json.charAt(j))) {
                        j++;
                    }
                    if (j < json.length() && json.charAt(j) == ':') {
                        return valueAt(json, j + 1);
                    }
                }
                inString = true;
            }
        }
        return null;
    }

    private static String valueAt(String json, int from) {
        int i = from;
        while (i < json.length() && Character.isWhitespace(json.charAt(i))) {
            i++;
        }
        if (i >= json.length()) {
            return null;
        }
        char open = json.charAt(i);
        if (open == '"') {
            for (int j = i + 1; j < json.length(); j++) {
                char c = json.charAt(j);
                if (c == '\\') {
                    j++;
                } else if (c == '"') {
                    return json.substring(i, j + 1);
                }
            }
            return null;
        }
        if (open != '{' && open != '[') {
            int j = i;
            while (j < json.length() && ",}]".indexOf(json.charAt(j)) < 0) {
                j++;
            }
            return json.substring(i, j).trim();
        }
        int depth = 0;
        boolean inString = false;
        for (int j = i; j < json.length(); j++) {
            char c = json.charAt(j);
            if (inString) {
                if (c == '\\') {
                    j++;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '{' || c == '[') {
                depth++;
            } else if (c == '}' || c == ']') {
                depth--;
                if (depth == 0) {
                    return json.substring(i, j + 1);
                }
            }
        }
        return null;
    }
}
