package com.yuanyuan.b2b.domain;

import java.text.Normalizer;
import java.util.Locale;

/** 上传文件名：只留文件名部分，去掉控制字符与双向排版字符，限长。 */
public final class AttachmentNames {

    static final int MAX_LENGTH = 120;

    private AttachmentNames() {}

    /** 清洗；清洗后为空返回 {@code attachment.<扩展名>}。扩展名与内容不符返回空串。 */
    public static String clean(String raw, AttachmentType type) {
        String s = raw == null ? "" : Normalizer.normalize(raw, Normalizer.Form.NFC);
        s = s.substring(Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\')) + 1);
        // Cc 控制、Cf 格式（含 U+202E 等双向控制）、Zl / Zp 分行、Cs 不成对代理、Windows 不许的字符
        s = s.replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}\\p{Cs}\"<>|:*?]", "").strip();
        int dot = s.lastIndexOf('.');
        String ext = dot < 0 ? "" : s.substring(dot + 1).toLowerCase(Locale.ROOT);
        String base = dot < 0 ? s : s.substring(0, dot).strip();
        if (ext.isEmpty()) {
            ext = type.extension();
        } else if (!type.extensions().contains(ext)) {
            return "";
        }
        if (base.isEmpty()) {
            base = "attachment";
        }
        int max = MAX_LENGTH - ext.length() - 1;
        if (base.length() > max) {
            int end = Character.isHighSurrogate(base.charAt(max - 1)) ? max - 1 : max;
            base = base.substring(0, end);
        }
        return base + "." + ext;
    }
}
