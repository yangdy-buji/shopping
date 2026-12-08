package com.yuanyuan.pluginkit;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** 签名比对。 */
public final class PluginDigests {

    private PluginDigests() {}

    /** 常量时间比较两段文本（按 UTF-8 字节），用于 webhook 签名校验，避免按耗时猜签名；任一为 null 为 false。 */
    public static boolean constantTimeEquals(String expected, String actual) {
        if (expected == null || actual == null) {
            return false;
        }
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8), actual.getBytes(StandardCharsets.UTF_8));
    }
}
