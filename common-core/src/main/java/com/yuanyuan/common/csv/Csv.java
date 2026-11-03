package com.yuanyuan.common.csv;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/** CSV 生成（与 report 模块 report.domain.Csv 同一实现，供接口层导出复用，iteration-4 #336）（RFC 4180：逗号分隔、CRLF 换行、含逗号 / 引号 / 换行的字段加双引号；以 = + - @ 开头的文本加前导单引号，防公式注入）。 */
public final class Csv {

    private final StringBuilder sb = new StringBuilder();
    private int rows;

    public Csv header(String... cols) {
        line(List.of(cols));
        return this;
    }

    public Csv row(Object... values) {
        line(java.util.Arrays.stream(values)
                .map(v -> v == null ? "" : v.toString())
                .toList());
        rows++;
        return this;
    }

    public int rows() {
        return rows;
    }

    public String content() {
        return sb.toString();
    }

    private void line(List<String> cols) {
        for (int i = 0; i < cols.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(escape(cols.get(i)));
        }
        sb.append("\r\n");
    }

    public static String escape(String v) {
        String s = v;
        if (!s.isEmpty() && "=+@".indexOf(s.charAt(0)) >= 0 || (s.startsWith("-") && !s.matches("-\\d+(\\.\\d+)?"))) {
            s = "'" + s;
        }
        if (s.contains(",") || s.contains("\"") || s.contains("\n") || s.contains("\r")) {
            return "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }

    public static String sha256(String content) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
