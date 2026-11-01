package com.yuanyuan.product.domain.listing;

import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 正文内容规则（违禁词、功效宣称与未经证实的认证、价格促销、原始 HTML 与外链、全大写单词）。
 * 一期内置词表；运营维护的合规规则库（compliance_rule，站内发品助手一并上线）就绪后改为从规则库加载。
 */
public final class ContentRules {

    private ContentRules() {}

    public record Hit(IssueCode code, String matched) {}

    private static final Pattern HTML = Pattern.compile(
            "<\\s*/?\\s*[a-zA-Z][a-zA-Z0-9-]*(\\s[^<>]*)?/?\\s*>|<!--|javascript\\s*:|on[a-z]+\\s*=\\s*[\"']",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern LINK = Pattern.compile(
            "https?://\\S+|\\bwww\\.[a-z0-9-]+\\.[a-z]{2,}\\S*|\\]\\([^)]*\\)", Pattern.CASE_INSENSITIVE);

    private static final Pattern PRICE = Pattern.compile(
            "\\$\\s?\\d|\\b\\d+(\\.\\d{1,2})?\\s?(usd|dollars?)\\b|\\b\\d{1,3}\\s?%\\s?off\\b"
                    + "|\\b(on sale|for sale|sale price|discount(ed)?|coupons?|promo(tion)?( code)?|clearance|free shipping"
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

    private static final Pattern PROHIBITED = Pattern.compile(
            "(#\\s?1\\b|\\bnumber one\\b|\\bbest[- ]?sell(er|ing)\\b|\\btop[- ]rated\\b|\\b100% (satisfaction )?guaranteed\\b"
                    + "|\\bguaranteed\\b|\\bamazon'?s choice\\b|\\breplica\\b|\\bknock[- ]?off\\b|\\bcounterfeit\\b"
                    + "|\\bhottest\\b|\\bworld'?s best\\b|\\bbest in the world\\b|\\bmiracle\\b)",
            Pattern.CASE_INSENSITIVE);

    /** 允许的大写缩写（单位、接口与认证缩写等）。 */
    private static final Pattern ALL_CAPS_WORD = Pattern.compile("\\b[A-Z]{5,}\\b");

    private static final List<String> CAPS_ALLOWED = List.of(
            "HDMI", "QLED", "OLED", "NVME", "SATA", "DDR4", "DDR5", "HEPA", "MIDI", "IPX4", "IPX7", "LCD", "RGB",
            "WIFI", "USB", "ANSI", "CPSIA", "NIOSH", "ASTM");

    public static Optional<Hit> html(String text) {
        return find(HTML, text, IssueCode.CONTENT_HTML);
    }

    public static Optional<Hit> link(String text) {
        return find(LINK, text, IssueCode.CONTENT_HTML);
    }

    public static Optional<Hit> priceOrPromo(String text) {
        return find(PRICE, text, IssueCode.CONTENT_PRICE_OR_PROMO);
    }

    public static Optional<Hit> prohibited(String text) {
        return find(PROHIBITED, text, IssueCode.CONTENT_PROHIBITED_WORD);
    }

    public static Optional<Hit> healthClaim(String text) {
        if (text == null) {
            return Optional.empty();
        }
        Optional<Hit> phrase = find(HEALTH_PHRASE, text, IssueCode.CONTENT_HEALTH_CLAIM);
        if (phrase.isPresent()) {
            return phrase;
        }
        for (String sentence : text.split("[.!?\\n;]")) {
            Matcher v = HEALTH_VERB.matcher(sentence);
            Matcher d = DISEASE.matcher(sentence);
            if (v.find() && d.find()) {
                return Optional.of(new Hit(IssueCode.CONTENT_HEALTH_CLAIM, v.group() + " … " + d.group()));
            }
        }
        return Optional.empty();
    }

    /** 标题中的全大写单词（5 个字母以上、非常见缩写）。 */
    public static Optional<Hit> allCaps(String text) {
        if (text == null) {
            return Optional.empty();
        }
        Matcher m = ALL_CAPS_WORD.matcher(text);
        while (m.find()) {
            if (!CAPS_ALLOWED.contains(m.group())) {
                return Optional.of(new Hit(IssueCode.CONTENT_PROHIBITED_WORD, m.group()));
            }
        }
        return Optional.empty();
    }

    private static Optional<Hit> find(Pattern p, String text, IssueCode code) {
        if (text == null) {
            return Optional.empty();
        }
        Matcher m = p.matcher(text);
        return m.find() ? Optional.of(new Hit(code, m.group().trim())) : Optional.empty();
    }
}
