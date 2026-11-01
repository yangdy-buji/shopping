package com.yuanyuan.product.domain.listing;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 正文内容规则（违禁词、功效宣称与未经证实的认证、价格促销与金额、原始 HTML 与外链、全大写单词）。每个规则返回全部命中（每处一条
 * Issue），不只第一处。一期内置词表；运营维护的合规规则库（compliance_rule，站内发品助手一并上线）就绪后改为从规则库加载。
 */
public final class ContentRules {

    private ContentRules() {}

    public record Hit(IssueCode code, String matched) {}

    private static final Pattern HTML = Pattern.compile(
            "<\\s*/?\\s*[a-zA-Z][a-zA-Z0-9-]*(\\s[^<>]*)?/?\\s*>|<!--|javascript\\s*:|on[a-z]+\\s*=\\s*[\"']",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern LINK = Pattern.compile(
            "https?://\\S+|\\bwww\\.[a-z0-9-]+\\.[a-z]{2,}\\S*|\\]\\([^)]*\\)", Pattern.CASE_INSENSITIVE);

    /** 价格、金额（货币符号或货币单位 + 数字，含“2 cents”这类运行成本）与促销词。 */
    private static final Pattern PRICE = Pattern.compile(
            "\\$\\s?\\d[\\d,]*(?:\\.\\d{1,2})?"
                    + "|\\b\\d[\\d,]*(?:\\.\\d{1,2})?\\s?(?:usd|dollars?|cents?|bucks)\\b"
                    + "|\\b\\d+(?:\\.\\d+)?\\s?¢"
                    + "|\\b\\d{1,3}\\s?%\\s?off\\b"
                    + "|\\b(?:on sale|for sale|sale price|discount(?:ed)?|coupons?|promo(?:tion)?(?: code)?|clearance|free shipping"
                    + "|limited[- ]time|deal of the day|best price|lowest price|cheapest|bogo|buy one,? get one"
                    + "|save \\d+|special offer|price drop)\\b",
            Pattern.CASE_INSENSITIVE);

    /** 功效宣称：动词 + 疾病词（同一句中），以及固定的未经证实认证。 */
    private static final Pattern HEALTH_PHRASE = Pattern.compile(
            "\\b(fda[- ]?(approved|certified|registered|cleared)|clinically (proven|tested)|doctor[- ]recommended"
                    + "|medical[- ]grade|epa[- ]approved|cures?\\b|kills? (99(\\.9+)?% of )?(germs|viruses|bacteria)"
                    + "|anti[- ]?(viral|cancer|aging cure))",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern HEALTH_VERB = Pattern.compile(
            "\\b(treats?|treating|treatment of|prevents?|preventing|heals?|healing|relieves?|relief from|reverses?|diagnos(e|es|is))\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern DISEASE = Pattern.compile(
            "\\b(diseases?|cancer|diabetes|covid(-19)?|coronavirus|flu|influenza|infections?|arthritis|asthma|depression"
                    + "|anxiety disorder|hypertension|alzheimer'?s|insomnia|obesity|acne|eczema|psoriasis|allerg(y|ies)|virus(es)?)\\b",
            Pattern.CASE_INSENSITIVE);

    /**
     * 违禁词：最高级与排名（best / greatest / finest / #1 / number one / top-rated / best-selling …）、保证（guarantee、guaranteed、
     * risk-free）、平台背书与仿冒词。“for best results”“best suited / used / before”这类使用说明不算。
     */
    private static final Pattern PROHIBITED = Pattern.compile(
            "(#\\s?1\\b|\\bnumber (?:one|1)\\b|\\bbest[- ]?sell(?:er|ers|ing)\\b|\\btop[- ](?:rated|selling)\\b"
                    + "|(?<!\\bfor )\\bbest\\b(?![- ]?sell)(?!\\s+(?:results?|suited|used|before)\\b)"
                    + "|\\bgreatest\\b|\\bfinest\\b|\\bguarantee[sd]?\\b|\\brisk[- ]free\\b"
                    + "|\\bamazon'?s choice\\b|\\breplica\\b|\\bknock[- ]?off\\b|\\bcounterfeit\\b"
                    + "|\\bhottest\\b|\\bmiracle\\b)",
            Pattern.CASE_INSENSITIVE);

    /** 全大写单词：4 个字母以上（大小写敏感），常见缩写、单位、接口与认证名除外，品牌名中的大写词也除外。 */
    private static final Pattern ALL_CAPS_WORD = Pattern.compile("\\b[A-Z]{4,}\\b");

    private static final Set<String> CAPS_ALLOWED = Set.of(
            "HDMI", "QLED", "OLED", "AMOLED", "NVME", "SATA", "PCIE", "DDR4", "DDR5", "HEPA", "MIDI", "IPX4", "IPX7",
            "WIFI", "ANSI", "CPSIA", "NIOSH", "ASTM", "NEMA", "IEEE", "QWERTY", "AZERTY", "QWERTZ", "WLAN", "DSLR",
            "SDXC", "SDHC", "AAAA", "DLSS", "UHD", "PFAS", "PFOA", "ENERGY", "STAR", "LIPO", "USPS", "NOAA", "NASA",
            "JPEG", "MPEG", "ISBN", "GTIN", "ASIN", "EPEAT", "RoHS", "NSF", "FSC", "CSA", "SAE", "AWG", "VESA", "NTSC",
            "HDCP", "ATSC", "AMD", "UEFI", "BIOS", "LPDDR", "GDDR", "ISO", "CMYK", "DPI");

    public static List<Hit> html(String text) {
        return findAll(HTML, text, IssueCode.CONTENT_HTML);
    }

    public static List<Hit> link(String text) {
        return findAll(LINK, text, IssueCode.CONTENT_HTML);
    }

    public static List<Hit> priceOrPromo(String text) {
        return findAll(PRICE, text, IssueCode.CONTENT_PRICE_OR_PROMO);
    }

    public static List<Hit> prohibited(String text) {
        return findAll(PROHIBITED, text, IssueCode.CONTENT_PROHIBITED_WORD);
    }

    public static List<Hit> healthClaim(String text) {
        List<Hit> out = new ArrayList<>(findAll(HEALTH_PHRASE, text, IssueCode.CONTENT_HEALTH_CLAIM));
        if (text == null) {
            return out;
        }
        for (String sentence : text.split("[.!?\\n;]")) {
            Matcher v = HEALTH_VERB.matcher(sentence);
            Matcher d = DISEASE.matcher(sentence);
            if (v.find() && d.find()) {
                out.add(new Hit(IssueCode.CONTENT_HEALTH_CLAIM, v.group() + " … " + d.group()));
            }
        }
        return out;
    }

    /** 全大写单词（WARNING）；exempt 中出现的单词（如品牌名 ASUS）不算。 */
    public static List<Hit> allCaps(String text, String exempt) {
        List<Hit> out = new ArrayList<>();
        if (text == null) {
            return out;
        }
        String brandWords = exempt == null ? "" : " " + exempt.toUpperCase(Locale.ROOT) + " ";
        Matcher m = ALL_CAPS_WORD.matcher(text);
        while (m.find()) {
            String w = m.group();
            if (!CAPS_ALLOWED.contains(w) && !brandWords.matches("(?s).*\\b" + Pattern.quote(w) + "\\b.*")) {
                out.add(new Hit(IssueCode.CONTENT_PROHIBITED_WORD, w));
            }
        }
        return out;
    }

    private static List<Hit> findAll(Pattern p, String text, IssueCode code) {
        List<Hit> out = new ArrayList<>();
        if (text == null) {
            return out;
        }
        Matcher m = p.matcher(text);
        while (m.find()) {
            out.add(new Hit(code, m.group().trim()));
        }
        return out;
    }
}
