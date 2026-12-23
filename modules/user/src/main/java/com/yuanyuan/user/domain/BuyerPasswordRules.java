package com.yuanyuan.user.domain;

import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * 买家登录密码的强度规则（中国站注册登录分离，cn-#90）：8–64 位，只用可见的 ASCII 字符（字母、数字、符号，不含空格），须同时含字母和数字；
 * 不能含本人手机号，也不能是一猜就中的常见组合（“常见词 / 连续或重复字符”去掉后剩下不足 4 个字符，如 {@code abc12345}、{@code password1}、
 * {@code a1234567}）。员工密码另有规则（至少 12 位，AdminCredentials）。
 */
public final class BuyerPasswordRules {

    public static final int MIN = 8;
    public static final int MAX = 64;

    /** 去掉常见组合后至少还要剩下的字符数。 */
    private static final int MIN_UNPREDICTABLE = 4;

    /** 连续、重复或键盘顺序的字符达到这个长度才算“组合”。 */
    private static final int MIN_RUN = 3;

    private static final String[] SEQUENCES = {
        "abcdefghijklmnopqrstuvwxyz", "01234567890", "qwertyuiop", "asdfghjkl", "zxcvbnm",
    };

    /** 整个密码就是这些的（不分大小写）直接拒绝：不构成连续字符、但在泄露密码里很常见。 */
    private static final Set<String> COMMON = Set.of(
            "1qaz2wsx",
            "1qaz2wsx3edc",
            "1q2w3e4r",
            "1q2w3e4r5t",
            "q1w2e3r4",
            "q1w2e3r4t5",
            "a1b2c3d4",
            "1a2b3c4d",
            "a1s2d3f4",
            "zaq12wsx",
            "p@ssw0rd",
            "passw0rd");

    /** 常见词与数字，长的在前（先去掉长的）。 */
    private static final String[] COMMON_PARTS = {
        "password",
        "iloveyou",
        "woaini",
        "5201314",
        "welcome",
        "passwd",
        "vsshop",
        "taobao",
        "admin",
        "login",
        "hello",
        "1314",
        "520",
    };

    /** 违规原因（资源 key AUTH_PASSWORD_RULES 与 AUTH_PASSWORD_RULES.xxx）。 */
    public enum Problem {
        LENGTH("length"),
        CHARACTERS("characters"),
        LETTER_AND_DIGIT("letterAndDigit"),
        CONTAINS_PHONE("containsPhone"),
        TOO_COMMON("tooCommon");

        private final String variant;

        Problem(String variant) {
            this.variant = variant;
        }

        public String variant() {
            return variant;
        }
    }

    private BuyerPasswordRules() {}

    /** @param phone 本人手机号（E.164），没有时为 null */
    public static Optional<Problem> check(String password, String phone) {
        if (password == null || password.length() < MIN || password.length() > MAX) {
            return Optional.of(Problem.LENGTH);
        }
        if (password.chars().anyMatch(c -> c <= ' ' || c > '~')) {
            return Optional.of(Problem.CHARACTERS);
        }
        if (password.chars().noneMatch(BuyerPasswordRules::letter)
                || password.chars().noneMatch(BuyerPasswordRules::digit)) {
            return Optional.of(Problem.LETTER_AND_DIGIT);
        }
        String national = phone == null ? "" : phone.startsWith("+86") ? phone.substring(3) : phone.replace("+", "");
        if (!national.isEmpty() && password.contains(national)) {
            return Optional.of(Problem.CONTAINS_PHONE);
        }
        String lower = password.toLowerCase(Locale.ROOT);
        if (COMMON.contains(lower) || unpredictable(lower) < MIN_UNPREDICTABLE) {
            return Optional.of(Problem.TOO_COMMON);
        }
        return Optional.empty();
    }

    /** 去掉常见词、连续（正反）、重复与键盘顺序的片段后剩下的字符数。 */
    private static int unpredictable(String lower) {
        String s = lower;
        for (String part : COMMON_PARTS) {
            // 换成空格而不是删掉：前后两段不会拼成新的连续片段
            s = s.replace(part, " ");
        }
        int left = 0;
        int i = 0;
        while (i < s.length()) {
            int run = runLength(s, i);
            if (run >= MIN_RUN) {
                i += run;
                continue;
            }
            if (s.charAt(i) != ' ') {
                left++;
            }
            i++;
        }
        return left;
    }

    /** 从 start 开始的最长“重复 / 连续 / 键盘顺序”片段长度。 */
    private static int runLength(String s, int start) {
        int best = 1;
        while (start + best < s.length() && s.charAt(start + best) == s.charAt(start)) {
            best++;
        }
        for (String seq : SEQUENCES) {
            best = Math.max(best, matchLength(s, start, seq));
            best = Math.max(
                    best, matchLength(s, start, new StringBuilder(seq).reverse().toString()));
        }
        return best;
    }

    private static int matchLength(String s, int start, String seq) {
        int best = 0;
        for (int from = seq.indexOf(s.charAt(start)); from >= 0; from = seq.indexOf(s.charAt(start), from + 1)) {
            int n = 0;
            while (start + n < s.length() && from + n < seq.length() && s.charAt(start + n) == seq.charAt(from + n)) {
                n++;
            }
            best = Math.max(best, n);
        }
        return best;
    }

    private static boolean letter(int c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    private static boolean digit(int c) {
        return c >= '0' && c <= '9';
    }
}
