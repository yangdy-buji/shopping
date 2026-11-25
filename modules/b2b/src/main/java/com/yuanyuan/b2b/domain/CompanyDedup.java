package com.yuanyuan.b2b.domain;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/** 公司去重键 = 规范化名称 + 企业邮箱域名。免费邮箱、名称规范化后为空的不去重。 */
public final class CompanyDedup {

    private static final Set<String> SUFFIXES = Set.of(
            "inc",
            "incorporated",
            "llc",
            "ltd",
            "limited",
            "co",
            "corp",
            "corporation",
            "company",
            "gmbh",
            "plc",
            "srl",
            "bv");
    private static final String[] ZH_SUFFIXES = {"股份有限公司", "有限责任公司", "有限公司", "公司"};

    private CompanyDedup() {}

    /** 大小写、全半角、标点、空白与公司类型后缀不影响比较。 */
    public static String normalize(String name) {
        if (name == null) {
            return "";
        }
        String s = Normalizer.normalize(name, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT)
                // L.L.C. 与 LLC、O'Neil 与 ONeil 相同
                .replaceAll("[.'’]", "")
                .replaceAll("[^\\p{L}\\p{N}]+", " ")
                .strip();
        String[] words = s.split(" ");
        int end = words.length;
        while (end > 1 && SUFFIXES.contains(words[end - 1])) {
            end--;
        }
        String joined = String.join("", java.util.Arrays.copyOf(words, end));
        for (String suffix : ZH_SUFFIXES) {
            if (joined.length() > suffix.length() && joined.endsWith(suffix)) {
                return joined.substring(0, joined.length() - suffix.length());
            }
        }
        return joined;
    }

    /** 去重键的明文（落库前取 HMAC）。 */
    public static Optional<String> key(String companyName, String email) {
        int at = email == null ? -1 : email.lastIndexOf('@');
        if (at < 0) {
            return Optional.empty();
        }
        String domain = email.substring(at + 1).strip().toLowerCase(Locale.ROOT);
        String name = normalize(companyName);
        if (name.isEmpty() || FreeMailDomains.isFree(domain)) {
            return Optional.empty();
        }
        return Optional.of(name + "|" + domain);
    }
}
