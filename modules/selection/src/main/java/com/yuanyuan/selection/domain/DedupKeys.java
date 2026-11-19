package com.yuanyuan.selection.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

/** 平台默认提供方的去重键（同一输入稳定）。 */
public final class DedupKeys {

    private DedupKeys() {}

    /** 关键词归一：小写、空白折叠。 */
    public static String normalize(String text) {
        return text == null
                ? ""
                : text.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").strip();
    }

    /** {@code 前缀|sha256(各部分以 | 相连)}（64 位十六进制）。 */
    public static String of(String prefix, String... parts) {
        return prefix + "|" + sha256(String.join("|", parts));
    }

    public static String sha256(String s) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
