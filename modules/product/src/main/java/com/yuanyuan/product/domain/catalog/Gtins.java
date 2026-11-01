package com.yuanyuan.product.domain.catalog;

import com.yuanyuan.common.BizException;
import com.yuanyuan.product.api.ProductError;

/** GTIN / UPC / EAN：去掉空格与连字符后校验校验位（GS1 mod 10），规范化为 14 位（左补 0）。 */
public final class Gtins {

    private Gtins() {}

    /** 空值返回 null；非法抛 PRODUCT_GTIN_INVALID。 */
    public static String normalize(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String digits = raw.replaceAll("[\\s-]", "");
        if (!digits.matches("\\d{8}|\\d{12}|\\d{13}|\\d{14}") || !checkDigitValid(digits)) {
            throw new BizException(ProductError.PRODUCT_GTIN_INVALID);
        }
        return "0".repeat(14 - digits.length()) + digits;
    }

    public static boolean isValid(String raw) {
        try {
            return normalize(raw) != null;
        } catch (BizException e) {
            return false;
        }
    }

    static boolean checkDigitValid(String digits) {
        int sum = 0;
        int n = digits.length();
        for (int i = 0; i < n - 1; i++) {
            int d = digits.charAt(i) - '0';
            // 从校验位左边一位开始，奇数位（自右向左）乘 3
            sum += ((n - 1 - i) % 2 == 1) ? d * 3 : d;
        }
        int check = (10 - sum % 10) % 10;
        return check == digits.charAt(n - 1) - '0';
    }
}
