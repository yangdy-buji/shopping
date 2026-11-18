package com.yuanyuan.search.domain;

/** GTIN 校验（GS1：8、12、13、14 位数字，末位为校验位）。商品 feed 只申报合法的 GTIN，不合法按无 GTIN 处理（评审页 A11）。 */
public final class Gtins {

    private Gtins() {}

    /** @return 合法时返回去掉空白的 GTIN，否则为空 */
    public static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.strip();
        if (!s.matches("\\d{8}|\\d{12,14}")) {
            return null;
        }
        // 全 0 是占位值，Merchant Center 会拒绝
        if (s.chars().allMatch(c -> c == '0')) {
            return null;
        }
        return checkDigitOk(s) ? s : null;
    }

    static boolean checkDigitOk(String digits) {
        int sum = 0;
        int n = digits.length();
        // 从校验位左边一位起向左，奇数位乘 3、偶数位乘 1
        for (int i = n - 2, pos = 1; i >= 0; i--, pos++) {
            int d = digits.charAt(i) - '0';
            sum += (pos % 2 == 1) ? d * 3 : d;
        }
        int check = (10 - sum % 10) % 10;
        return check == digits.charAt(n - 1) - '0';
    }
}
