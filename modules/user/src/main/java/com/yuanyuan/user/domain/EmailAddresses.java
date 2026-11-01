package com.yuanyuan.user.domain;

import java.util.Locale;
import java.util.regex.Pattern;

/** 邮箱规范化、格式校验与掩码（j***@gmail.com）。 */
public final class EmailAddresses {

    private static final Pattern FORMAT = Pattern.compile("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$");

    private EmailAddresses() {}

    public static String normalize(String email) {
        return email == null ? null : email.trim().toLowerCase(Locale.ROOT);
    }

    public static boolean isValid(String email) {
        return email != null
                && email.length() <= 254
                && FORMAT.matcher(email.trim()).matches();
    }

    public static String mask(String email) {
        if (email == null || !email.contains("@")) {
            return "***";
        }
        int at = email.indexOf('@');
        return email.charAt(0) + "***" + email.substring(at);
    }
}
