package com.yuanyuan.b2b.domain;

import java.util.Locale;
import java.util.Set;

/** 免费 / 个人邮箱的域名：不能代表公司，不参与公司去重。 */
public final class FreeMailDomains {

    private static final Set<String> DOMAINS = Set.of(
            // 全球
            "gmail.com",
            "googlemail.com",
            "outlook.com",
            "hotmail.com",
            "live.com",
            "msn.com",
            "icloud.com",
            "me.com",
            "mac.com",
            "aol.com",
            "aim.com",
            "proton.me",
            "protonmail.com",
            "pm.me",
            "gmx.com",
            "gmx.net",
            "gmx.de",
            "web.de",
            "mail.com",
            "email.com",
            "zoho.com",
            "zohomail.com",
            "yandex.com",
            "yandex.ru",
            "mail.ru",
            "inbox.com",
            "fastmail.com",
            "tutanota.com",
            "tuta.com",
            "hey.com",
            "ymail.com",
            "rocketmail.com",
            // 美加运营商
            "comcast.net",
            "verizon.net",
            "att.net",
            "sbcglobal.net",
            "bellsouth.net",
            "cox.net",
            "charter.net",
            "earthlink.net",
            "optonline.net",
            "shaw.ca",
            "rogers.com",
            "sympatico.ca",
            // 欧洲与其他
            "orange.fr",
            "wanadoo.fr",
            "free.fr",
            "laposte.net",
            "libero.it",
            "t-online.de",
            "btinternet.com",
            "virginmedia.com",
            "naver.com",
            "daum.net",
            "hanmail.net",
            "rediffmail.com",
            "uol.com.br",
            "bol.com.br",
            "terra.com.br",
            // 中文
            "qq.com",
            "vip.qq.com",
            "foxmail.com",
            "163.com",
            "vip.163.com",
            "126.com",
            "yeah.net",
            "139.com",
            "189.cn",
            "wo.cn",
            "sina.com",
            "sina.cn",
            "sohu.com",
            "aliyun.com",
            "21cn.com",
            "tom.com");

    /** 有各国后缀的同一家：yahoo.co.uk、hotmail.fr、live.ca、outlook.jp、gmx.at 等。 */
    private static final Set<String> FAMILIES = Set.of("yahoo", "hotmail", "live", "outlook", "gmx", "yandex");

    private static final Set<String> SECOND_LEVEL = Set.of("co", "com", "net", "org");

    private FreeMailDomains() {}

    public static boolean isFree(String domain) {
        if (domain == null || domain.isBlank()) {
            return true;
        }
        String d = domain.strip().toLowerCase(Locale.ROOT);
        if (DOMAINS.contains(d)) {
            return true;
        }
        String[] parts = d.split("\\.");
        if (!FAMILIES.contains(parts[0])) {
            return false;
        }
        // yahoo.com / yahoo.de；yahoo.co.uk / yahoo.com.br。yahoo.acme.com 不算
        return parts.length == 2 || (parts.length == 3 && SECOND_LEVEL.contains(parts[1]) && parts[2].length() == 2);
    }
}
