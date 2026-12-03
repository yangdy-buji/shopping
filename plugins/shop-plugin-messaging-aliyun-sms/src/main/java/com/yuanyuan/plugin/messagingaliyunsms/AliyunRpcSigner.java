package com.yuanyuan.plugin.messagingaliyunsms;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Base64;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 阿里云 RPC 风格接口的签名（SignatureVersion 1.0，HMAC-SHA1）：参数按名排序、逐个百分号编码后用 {@code &} 拼成规范化查询串，
 * 待签串 {@code 方法&%2F&编码(规范化查询串)}，密钥为 {@code AccessKeySecret&}，结果 Base64。编码规则：UTF-8 URL 编码后 {@code +}→{@code %20}、
 * {@code *}→{@code %2A}、{@code %7E}→{@code ~}。
 */
final class AliyunRpcSigner {

    private AliyunRpcSigner() {}

    static String percentEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8)
                .replace("+", "%20")
                .replace("*", "%2A")
                .replace("%7E", "~");
    }

    /** 规范化查询串（也是 POST 表单正文，不含 Signature）。 */
    static String canonicalQuery(Map<String, String> params) {
        return new TreeMap<>(params)
                .entrySet().stream()
                        .map(e -> percentEncode(e.getKey()) + "=" + percentEncode(e.getValue()))
                        .collect(Collectors.joining("&"));
    }

    static String sign(String method, Map<String, String> params, String accessKeySecret) {
        String toSign = method + "&" + percentEncode("/") + "&" + percentEncode(canonicalQuery(params));
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec((accessKeySecret + "&").getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
            return Base64.getEncoder().encodeToString(mac.doFinal(toSign.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA1 unavailable", e);
        }
    }
}
