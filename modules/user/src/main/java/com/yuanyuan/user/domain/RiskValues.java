package com.yuanyuan.user.domain;

import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.user.api.BuyerApi.Address;
import com.yuanyuan.user.api.RiskApi.BlockType;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 风控身份值的规范化、哈希与脱敏展示（设计变更 iteration-2 #70）。写入黑名单与判定时必须走同一套规范化，
 * 否则同一个值算出的哈希不一致。哈希为 HMAC-SHA256(类型:规范化值)：IP、邮箱域名、设备号等明文空间小，SHA-256 可被字典反推。
 *
 * <p>地址的规范化值为 {@link AddressNormalizer#normalizedHash}（即 user_address.normalized_hash），保证与地址簿合并口径一致。
 */
public final class RiskValues {

    private static final Pattern IPV4 = Pattern.compile("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$");
    private static final Pattern DOMAIN =
            Pattern.compile("^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$");
    private static final Pattern CARD_TYPE = Pattern.compile("^(CARD|WALLET|PAYPAL)$");

    private RiskValues() {}

    /** 规范化；格式不对返回 null。 */
    public static String normalize(BlockType type, String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String v = raw.trim();
        return switch (type) {
            case ACCOUNT -> v.matches("\\d{1,19}") ? String.valueOf(Long.parseLong(v)) : null;
            case EMAIL_DOMAIN -> emailDomain(v);
            case IP -> ip(v);
            case DEVICE -> v.length() <= 128 ? v : null;
            case CARD -> card(v);
            case ADDRESS -> address(v);
        };
    }

    /** 已规范化的值取 HMAC。 */
    public static String hash(byte[] hmacKey, BlockType type, String normalized) {
        return Hashes.hmacSha256Hex(hmacKey, type.name() + ":" + normalized);
    }

    /** 黑名单 value_display：只露够人工辨认的部分。 */
    public static String display(BlockType type, String raw, String normalized) {
        String v = raw.trim();
        return switch (type) {
            case ACCOUNT -> "user #" + normalized;
            case EMAIL_DOMAIN -> "@" + normalized;
            case IP -> PiiMasker.maskIp(normalized);
            case DEVICE -> prefix(normalized, 6);
            case CARD -> {
                int i = normalized.indexOf(':');
                yield normalized.substring(0, i) + ":" + prefix(normalized.substring(i + 1), 6);
            }
            case ADDRESS -> addressDisplay(v);
        };
    }

    static String emailDomain(String v) {
        String d = v.toLowerCase(Locale.ROOT);
        int at = d.lastIndexOf('@');
        if (at >= 0) {
            d = d.substring(at + 1);
        }
        if (d.endsWith(".")) {
            d = d.substring(0, d.length() - 1);
        }
        return d.length() <= 253 && DOMAIN.matcher(d).matches() ? d : null;
    }

    /** IPv4 去前导零；IPv6 小写并压缩为标准形式（不做 DNS 解析）。 */
    static String ip(String v) {
        var m = IPV4.matcher(v);
        if (m.matches()) {
            StringBuilder sb = new StringBuilder();
            for (int i = 1; i <= 4; i++) {
                int n = Integer.parseInt(m.group(i));
                if (n > 255) {
                    return null;
                }
                if (i > 1) {
                    sb.append('.');
                }
                sb.append(n);
            }
            return sb.toString();
        }
        if (v.indexOf(':') >= 0 && v.matches("[0-9A-Fa-f:.]+")) {
            try {
                // 只含十六进制、冒号与点的字面量不会触发 DNS 查询
                return compressIpv6(
                        java.net.InetAddress.getByName(v).getHostAddress().toLowerCase(Locale.ROOT));
            } catch (java.net.UnknownHostException e) {
                return null;
            }
        }
        return null;
    }

    /** Java 给出的 IPv6 为 8 组不压缩形式（IPv4 映射地址已转为 IPv4）；把最长的连续零组（≥ 2 组）压缩为 ::（RFC 5952）。 */
    static String compressIpv6(String full) {
        String[] g = full.split(":");
        if (g.length != 8) {
            return full;
        }
        int bestStart = -1;
        int bestLen = 0;
        for (int i = 0; i < 8; ) {
            if (g[i].equals("0")) {
                int j = i;
                while (j < 8 && g[j].equals("0")) {
                    j++;
                }
                if (j - i > bestLen) {
                    bestStart = i;
                    bestLen = j - i;
                }
                i = j;
            } else {
                i++;
            }
        }
        if (bestLen < 2) {
            return full;
        }
        String head = String.join(":", java.util.Arrays.copyOfRange(g, 0, bestStart));
        String tail = String.join(":", java.util.Arrays.copyOfRange(g, bestStart + bestLen, 8));
        return head + "::" + tail;
    }

    static String card(String v) {
        int i = v.indexOf(':');
        if (i <= 0 || i == v.length() - 1) {
            return null;
        }
        String type = v.substring(0, i).trim().toUpperCase(Locale.ROOT);
        String id = v.substring(i + 1).trim();
        return CARD_TYPE.matcher(type).matches() && !id.isEmpty() && id.length() <= 128 ? type + ":" + id : null;
    }

    /** line1|line2|city|region|postalCode[|country] → 地址标准化哈希。 */
    static String address(String v) {
        String[] p = v.split("\\|", -1);
        if (p.length < 5 || p.length > 6 || p[0].isBlank() || p[4].isBlank()) {
            return null;
        }
        return AddressNormalizer.normalizedHash(toAddress(p));
    }

    private static Address toAddress(String[] p) {
        String country = p.length == 6 && !p[5].isBlank() ? p[5].trim() : "US";
        return new Address(null, null, country, p[3].trim(), p[2].trim(), p[0].trim(), p[1].trim(), p[4].trim());
    }

    /** 设计示例“123 MAIN ST *** CA”：门牌号也掩码，保留街道名与州。 */
    static String addressDisplay(String v) {
        String[] p = v.split("\\|", -1);
        String line1 = AddressNormalizer.norm(p[0]);
        String street = line1.replaceFirst("^\\d+\\s*", "");
        String region = p.length > 3 ? AddressNormalizer.norm(p[3]) : "";
        String s = "*** " + street + " *** " + region;
        return s.length() > 128 ? s.substring(0, 128) : s.trim();
    }

    private static String prefix(String v, int n) {
        return (v.length() <= n ? v.substring(0, Math.min(2, v.length())) : v.substring(0, n)) + PiiMasker.REDACTED;
    }
}
