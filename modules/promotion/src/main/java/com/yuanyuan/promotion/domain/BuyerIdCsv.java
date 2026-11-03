package com.yuanyuan.promotion.domain;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 上传文件发券的名单解析（营销“发券”UploadedFile；管理后台 #17；变更 iteration-4 #385）。一期 CSV 只收买家 id（不收邮箱等个人信息）：
 * 每行第一列为买家 id（逗号、分号、制表符分隔的其余列忽略），首行不是数字时视为表头跳过，空行跳过，去重保序；UTF-8，可带 BOM。
 */
public final class BuyerIdCsv {

    private BuyerIdCsv() {}

    /** 第 {@code line} 行（从 1 起）不是买家 id。 */
    public static final class BadLine extends RuntimeException {
        private final int line;

        BadLine(int line) {
            super("line " + line);
            this.line = line;
        }

        public int line() {
            return line;
        }
    }

    public static List<Long> parse(byte[] content) {
        String text = new String(content, StandardCharsets.UTF_8);
        if (text.startsWith("﻿")) {
            text = text.substring(1);
        }
        Set<Long> out = new LinkedHashSet<>();
        String[] lines = text.split("\r\n|\n|\r", -1);
        boolean first = true;
        for (int i = 0; i < lines.length; i++) {
            String cell = firstCell(lines[i]);
            if (cell.isEmpty()) {
                continue;
            }
            if (!cell.chars().allMatch(Character::isDigit) || cell.length() > 19) {
                if (first) {
                    first = false;
                    continue;
                }
                throw new BadLine(i + 1);
            }
            first = false;
            long id;
            try {
                id = Long.parseLong(cell);
            } catch (NumberFormatException e) {
                throw new BadLine(i + 1);
            }
            if (id <= 0) {
                throw new BadLine(i + 1);
            }
            out.add(id);
        }
        return new ArrayList<>(out);
    }

    private static String firstCell(String line) {
        String s = line;
        for (char sep : new char[] {',', ';', '\t'}) {
            int k = s.indexOf(sep);
            if (k >= 0) {
                s = s.substring(0, k);
            }
        }
        s = s.trim();
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            s = s.substring(1, s.length() - 1).trim();
        }
        return s;
    }
}
