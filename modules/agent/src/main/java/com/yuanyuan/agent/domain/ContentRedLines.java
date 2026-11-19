package com.yuanyuan.agent.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 内容红线（平台 SPI 计划 G1，引流页「AI 内容生成」内容红线；选品页「广告与文案」禁用清单）：类别、规则号到违规码的对应、文本归一化，
 * 与内置兜底规则。规则库（product 合规规则集的 CONTENT_REDLINE 类，迁移 V202612229332 写入与 {@link #builtin()} 逐条相同的内容）是运营维护的来源；
 * 规则库当前版本里没有这一类时（例如运营发布的新版本删光了）用这里的内置规则兜底，保证红线始终在。纯函数。
 *
 * <p>判定「宁严勿松」：「Made in USA-style」这类边界写法同样命中；大小写与全角变形（「ＭＡＤＥ ＩＮ usa」）经 {@link #normalize} 后同样命中。
 */
public final class ContentRedLines {

    private ContentRedLines() {}

    /** 违规码（资源 key {@code AGT_CONTENT.<code>}）。 */
    public static final String PROHIBITED_WORD = "PROHIBITED_WORD";

    public static final String HEALTH_CLAIM = "HEALTH_CLAIM";
    public static final String UNPROVEN_EFFICACY = "UNPROVEN_EFFICACY";
    public static final String ORIGIN_CLAIM = "ORIGIN_CLAIM";
    public static final String CERT_CLAIM = "CERT_CLAIM";
    public static final String FAKE_URGENCY = "FAKE_URGENCY";
    public static final String FAKE_REVIEW = "FAKE_REVIEW";
    public static final String IMPERSONATION = "IMPERSONATION";
    /** 运营新增的 CONTENT_REDLINE 规则，规则号不带已知类别。 */
    public static final String CONTENT_REDLINE = "CONTENT_REDLINE";

    /** 资源 key 前缀。 */
    public static final String MESSAGE_PREFIX = "AGT_CONTENT.";

    /** 一条内置规则（规则号 {@code redline.<类别>.<名>}；正则，不区分大小写，在归一化后的文本上匹配）。 */
    public record RedLineRule(String code, String pattern) {}

    /** 一处命中：[start, end) 为在原文（与归一化文本等长）里的下标。 */
    public record Hit(String violationCode, String ruleCode, String matched, int start, int end) {}

    private static final List<RedLineRule> BUILTIN = List.of(
            new RedLineRule(
                    "redline.efficacy.claims",
                    "\\b(?:100% (?:effective|safe|natural)|works (?:instantly|overnight|for everyone)|instant results?|guaranteed (?:results?|to work)|scientifically proven|proven to (?:work|cure|heal|reduce|boost|prevent)|miracle (?:cure|results?)|permanent(?:ly)? (?:results?|cure|removes?)|lose \\d+ ?(?:lbs?|pounds|kg) in)\\b"),
            new RedLineRule(
                    "redline.origin.usa",
                    "\\b(?:made|manufactured|produced|assembled|built|crafted|sourced)\\s+in\\s+(?:the\\s+)?(?:usa|u\\.s\\.a\\.?|u\\.s\\.|us|america|united states)(?![a-z])|\\b(?:american|usa|us)[- ]made\\b"),
            new RedLineRule(
                    "redline.origin.country",
                    "\\b(?:made|manufactured|produced) in (?:china|germany|japan|italy|france|korea|canada|mexico|vietnam|india|uk|england|europe|the eu)\\b"),
            new RedLineRule(
                    "redline.cert.mark",
                    "\\b(?:fda|epa|usda|fcc|ce|ul|etl|nsf|cpsc|ansi|astm|dot|energy star)[- ]?(?:approved|certified|registered|cleared|listed|compliant|tested|marked)\\b"),
            new RedLineRule(
                    "redline.cert.by",
                    "\\b(?:certified|approved|endorsed|recommended) by (?:the )?(?:fda|epa|usda|ama|ada|cdc|who|doctors|dentists|dermatologists)\\b"),
            new RedLineRule(
                    "redline.urgency.phrases",
                    "\\b(?:only today|today only|last chance|ends (?:tonight|today|soon)|hurry(?: up)?|only \\d+ left|limited stock|while (?:supplies|stocks?) last|act now|selling fast|almost (?:gone|sold out)|don'?t miss out|final hours?|offer expires)\\b"),
            new RedLineRule(
                    "redline.persona.first-person",
                    "\\b(?:i (?:bought|ordered|purchased|got) (?:this|these|it|one)|i(?:'ve| have) been using (?:this|it|these)|my (?:customers|clients|husband|wife|kids?|mom|friends?) (?:love|loves|loved|swear)|customers (?:say|rave|love)|best purchase i(?:'ve| have)? ever|5[- ]stars? from me|as a (?:mom|mother|nurse|doctor|dentist),? i)\\b"),
            new RedLineRule(
                    "redline.impersonation.claims",
                    "\\b(?:as seen on (?:tv|shark tank|oprah)|official (?:partner|retailer|store|merchandise) of|(?:endorsed|used|worn|loved) by (?:celebrities|influencers|kim kardashian|oprah|taylor swift)|in collaboration with|collab with|dupe (?:of|for))\\b"),
            new RedLineRule(
                    "redline.impersonation.brands",
                    "\\b(?:nike|adidas|dyson|lululemon|yeti|gucci|louis vuitton|chanel|hermes|prada|rolex|disney|pixar|marvel|pokemon|lego|iphone|airpods|samsung galaxy)\\b"));

    private static final List<Pattern> COMPILED = BUILTIN.stream()
            .map(r -> Pattern.compile(r.pattern(), Pattern.CASE_INSENSITIVE))
            .toList();

    /** 内置规则（与规则库种子逐条相同，app 集成测试比对）。 */
    public static List<RedLineRule> builtin() {
        return BUILTIN;
    }

    /** 规则号 {@code redline.<类别>.…} 的类别对应的违规码；不带已知类别为 {@link #CONTENT_REDLINE}。 */
    public static String violationOf(String ruleCode) {
        if (ruleCode == null || !ruleCode.startsWith("redline.")) {
            return CONTENT_REDLINE;
        }
        String rest = ruleCode.substring("redline.".length());
        int dot = rest.indexOf('.');
        String category = dot < 0 ? rest : rest.substring(0, dot);
        return switch (category) {
            case "efficacy" -> UNPROVEN_EFFICACY;
            case "origin" -> ORIGIN_CLAIM;
            case "cert" -> CERT_CLAIM;
            case "urgency" -> FAKE_URGENCY;
            case "persona" -> FAKE_REVIEW;
            case "impersonation" -> IMPERSONATION;
            default -> CONTENT_REDLINE;
        };
    }

    /**
     * 逐字符归一化（长度不变，命中位置可直接用于原文高亮）：全角 ASCII（U+FF01–U+FF5E）折成半角、全角空格折成空格、
     * 弯引号折成直引号、逐字符转小写。不做 NFKC（会改变长度）。
     */
    public static String normalize(String text) {
        if (text == null) {
            return "";
        }
        char[] out = new char[text.length()];
        for (int i = 0; i < out.length; i++) {
            char c = text.charAt(i);
            if (c >= '！' && c <= '～') {
                c = (char) (c - 0xFEE0);
            } else if (c == '　') {
                c = ' ';
            } else if (c == '‘' || c == '’' || c == 'ʼ') {
                c = '\'';
            } else if (c == '“' || c == '”') {
                c = '"';
            }
            char lower = Character.toLowerCase(c);
            out[i] = Character.isSurrogate(c) ? c : lower;
        }
        return new String(out);
    }

    /** 用内置规则检查（规则库没有 CONTENT_REDLINE 类时的兜底；单测也经此覆盖每类红线）。text 为原文，内部先归一化。 */
    public static List<Hit> check(String text) {
        String normalized = normalize(text);
        List<Hit> out = new ArrayList<>();
        for (int i = 0; i < BUILTIN.size(); i++) {
            Matcher m = COMPILED.get(i).matcher(normalized);
            while (m.find()) {
                if (m.end() > m.start()) {
                    String code = BUILTIN.get(i).code();
                    out.add(new Hit(violationOf(code), code, text.substring(m.start(), m.end()), m.start(), m.end()));
                }
            }
        }
        return out;
    }

    /** 消息 key。 */
    public static String messageKey(String violationCode) {
        return MESSAGE_PREFIX + violationCode.toUpperCase(Locale.ROOT);
    }
}
