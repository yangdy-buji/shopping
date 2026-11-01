package com.yuanyuan.product.domain.listing;

/** GTIN（UPC-A 12 位、EAN-13、GTIN-14）：GS1 校验位与规范化为 14 位（product.gtin 的存储格式）。 */
public final class Gtin {

    private Gtin() {}

    public static boolean isWellFormed(String gtin) {
        return gtin != null && gtin.matches("\\d{12}|\\d{13}|\\d{14}");
    }

    /** GS1 模 10：从右往左（不含校验位）奇数位乘 3。 */
    public static boolean hasValidCheckDigit(String gtin) {
        if (!isWellFormed(gtin)) {
            return false;
        }
        int sum = 0;
        int n = gtin.length();
        for (int i = n - 2, pos = 1; i >= 0; i--, pos++) {
            int d = gtin.charAt(i) - '0';
            sum += (pos % 2 == 1) ? d * 3 : d;
        }
        int check = (10 - sum % 10) % 10;
        return check == gtin.charAt(n - 1) - '0';
    }

    public static String normalize(String gtin) {
        return "0".repeat(14 - gtin.length()) + gtin;
    }
}
