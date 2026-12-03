package com.yuanyuan.user.domain;

import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.user.api.BuyerApi.Address;
import java.util.Locale;
import java.util.Map;

/**
 * 地址标准化哈希（用户、商家与权限：Address.normalizedHash）：大写、去标点、常见缩写统一、邮编取前 5 位；
 * 不含收件人姓名与电话。限购、领券、风控按它合并“同一地址”。中国地址另一套口径（{@link #chinaHash}）。
 */
public final class AddressNormalizer {

    private static final Map<String, String> ABBR = Map.ofEntries(
            Map.entry("STREET", "ST"),
            Map.entry("AVENUE", "AVE"),
            Map.entry("BOULEVARD", "BLVD"),
            Map.entry("ROAD", "RD"),
            Map.entry("DRIVE", "DR"),
            Map.entry("LANE", "LN"),
            Map.entry("COURT", "CT"),
            Map.entry("PLACE", "PL"),
            Map.entry("SUITE", "STE"),
            Map.entry("APARTMENT", "APT"),
            Map.entry("NORTH", "N"),
            Map.entry("SOUTH", "S"),
            Map.entry("EAST", "E"),
            Map.entry("WEST", "W"));

    private AddressNormalizer() {}

    public static String normalizedHash(Address a) {
        if ("CN".equals(a.country())) {
            return chinaHash(a);
        }
        String zip5 = a.postalCode() == null ? "" : a.postalCode().trim();
        if (zip5.length() > 5) {
            zip5 = zip5.substring(0, 5);
        }
        String key = String.join(
                "|",
                norm(a.line1()),
                norm(a.line2()),
                norm(a.city()),
                norm(a.region()),
                zip5,
                norm(a.country() == null ? "US" : a.country()));
        return Hashes.sha256Hex(key);
    }

    /**
     * 中国地址（中国站设计 §5.5，变更 cn-#24）：区划代码 + 详细地址（去空白与标点、保留汉字与字母数字、字母大写）。省市区名称由区划代码
     * 决定，不重复进键；邮编可空，不进键。美国地址的口径不变（{@code norm} 会去掉汉字，不能用于中国地址）。
     */
    static String chinaHash(Address a) {
        String key = String.join(
                "|", "CN", a.regionCode() == null ? "" : a.regionCode(), normCn(a.line1()), normCn(a.line2()));
        return Hashes.sha256Hex(key);
    }

    static String normCn(String s) {
        if (s == null) {
            return "";
        }
        return s.toUpperCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
    }

    static String norm(String s) {
        if (s == null) {
            return "";
        }
        String[] words =
                s.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9 ]", " ").trim().split("\\s+");
        StringBuilder sb = new StringBuilder();
        for (String w : words) {
            if (w.isEmpty()) {
                continue;
            }
            if (!sb.isEmpty()) {
                sb.append(' ');
            }
            sb.append(ABBR.getOrDefault(w, w));
        }
        return sb.toString();
    }
}
