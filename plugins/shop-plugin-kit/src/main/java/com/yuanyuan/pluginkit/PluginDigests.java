package com.yuanyuan.pluginkit;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** 签名计算与比对。 */
public final class PluginDigests {

    private PluginDigests() {}

    /**
     * HMAC（{@code algorithm} 如 {@code HmacSHA256}、{@code HmacSHA1}）：返回原始摘要字节，编码（十六进制、Base64）与签名串拼法由各包自己定。
     * JDK 不支持该算法时抛 {@link IllegalStateException}（消息 {@code "<algorithm> unavailable"}）。
     */
    public static byte[] hmac(String algorithm, byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance(algorithm);
            mac.init(new SecretKeySpec(key, algorithm));
            return mac.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(algorithm + " unavailable", e);
        }
    }

    /** 常量时间比较两段文本（按 UTF-8 字节），用于 webhook 签名校验，避免按耗时猜签名；任一为 null 为 false。 */
    public static boolean constantTimeEquals(String expected, String actual) {
        if (expected == null || actual == null) {
            return false;
        }
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8), actual.getBytes(StandardCharsets.UTF_8));
    }
}
