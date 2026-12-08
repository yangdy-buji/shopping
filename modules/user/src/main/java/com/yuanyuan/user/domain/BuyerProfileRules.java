package com.yuanyuan.user.domain;

import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 买家资料规则（设计 BuyerApi.updateProfile；变更 iteration-5 #705）。昵称即买家站显示名，也用作评价作者名：
 * 去首尾空白、连续空白合并为一个空格；1–50 个字符（按 Unicode 码点计，列宽 VARCHAR(64)）；不得含控制字符、
 * 格式字符（零宽、双向覆盖等）、行 / 段分隔符、私用区与未分配码点。
 */
public final class BuyerProfileRules {

    public static final int NICKNAME_MAX = 50;

    private static final Pattern SPACES = Pattern.compile("[\\s\\u00A0\\u2000-\\u200A\\u202F\\u205F\\u3000]+");

    /** 违规原因（资源 key USER_PROFILE_INVALID.nicknameEmpty / nicknameTooLong / nicknameChars）。 */
    public enum NicknameProblem {
        EMPTY("nicknameEmpty"),
        TOO_LONG("nicknameTooLong"),
        INVISIBLE_CHARS("nicknameChars");

        private final String variant;

        NicknameProblem(String variant) {
            this.variant = variant;
        }

        public String variant() {
            return variant;
        }
    }

    private BuyerProfileRules() {}

    /**
     * 资料页显示的手机号（cn-#56）：中国大陆手机号 138****1234，其他号码只留末两位，没有或太短为 null。明文不下发给客户端。
     */
    public static String maskPhone(String phone) {
        if (phone == null || phone.isBlank()) {
            return null;
        }
        // 带国际区号又不是 +86 的（如 +1 415…，去掉符号后同样是 1 开头 11 位）不能按大陆手机号处理
        String trimmed = phone.strip();
        boolean foreign = trimmed.startsWith("+") && !trimmed.startsWith("+86");
        String cn = foreign ? null : com.yuanyuan.common.pii.PiiMasker.maskCnMobile(trimmed);
        if (cn != null) {
            return cn.substring(cn.indexOf('-') + 1);
        }
        String digits = phone.replaceAll("\\D", "");
        return digits.length() < 4 ? null : "***" + digits.substring(digits.length() - 2);
    }

    /** 规范化后的昵称；输入为空返回空字符串。 */
    public static String normalizeNickname(String raw) {
        if (raw == null) {
            return "";
        }
        return SPACES.matcher(raw).replaceAll(" ").strip();
    }

    /** 检查规范化后的昵称。 */
    public static Optional<NicknameProblem> check(String normalized) {
        if (normalized == null || normalized.isEmpty()) {
            return Optional.of(NicknameProblem.EMPTY);
        }
        if (normalized.codePoints().anyMatch(cp -> !allowed(cp))) {
            return Optional.of(NicknameProblem.INVISIBLE_CHARS);
        }
        if (normalized.codePointCount(0, normalized.length()) > NICKNAME_MAX) {
            return Optional.of(NicknameProblem.TOO_LONG);
        }
        return Optional.empty();
    }

    private static boolean allowed(int cp) {
        int type = Character.getType(cp);
        return type != Character.CONTROL
                && type != Character.FORMAT
                && type != Character.LINE_SEPARATOR
                && type != Character.PARAGRAPH_SEPARATOR
                && type != Character.PRIVATE_USE
                && type != Character.SURROGATE
                && type != Character.UNASSIGNED;
    }
}
