package com.yuanyuan.user.domain;

import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.user.api.BuyerApi.Address;
import java.util.Locale;
import java.util.Map;

/**
 * 地址标准化哈希（用户、商家与权限：Address.normalizedHash）：大写、去标点、常见缩写统一、邮编取前 5 位；
 * 不含收件人姓名与电话。限购、领券、风控按它合并“同一地址”。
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
