package com.yuanyuan.chat.domain;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 小分句里能归一成值的断言：金额（带费用种类）、时长（带说的是哪一段）、认证（名称 + 说法）、起订量。中英文写法归成同一个值，
 * 才能拿回答与公开原文比对。只认得出的算断言；认不出的数字由 {@link ChatReplyRules} 的数字规则拦。
 */
final class ChatClaims {

    private ChatClaims() {}

    enum Kind {
        MONEY,
        TIME,
        CERTIFICATION,
        MOQ
    }

    /** 一个断言：种类 + 规范化的值，如 {@code TIME SAMPLE:7-10wd}、{@code MONEY SAMPLE:usd:30}、{@code CERTIFICATION REACH:COMPLIANT}。 */
    record Claim(Kind kind, String value) {}

    /** 断言与它在小分句里的位置。 */
    record Found(Claim claim, int start, int end) {}

    // ---------------------------------------------------------------- 数

    static final String D = "(?:\\d{1,12}+(?:\\.\\d{1,6}+)?)";

    private static final List<String> UNITS = List.of(
            "zero",
            "one",
            "two",
            "three",
            "four",
            "five",
            "six",
            "seven",
            "eight",
            "nine",
            "ten",
            "eleven",
            "twelve",
            "thirteen",
            "fourteen",
            "fifteen",
            "sixteen",
            "seventeen",
            "eighteen",
            "nineteen");
    private static final List<String> TENS =
            List.of("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety");

    private static final Map<String, BigDecimal> WORDS = new HashMap<>();

    static {
        for (int i = 1; i < UNITS.size(); i++) {
            WORDS.put(UNITS.get(i), BigDecimal.valueOf(i));
        }
        for (int t = 0; t < TENS.size(); t++) {
            WORDS.put(TENS.get(t), BigDecimal.valueOf((t + 2) * 10L));
            for (int u = 1; u <= 9; u++) {
                WORDS.put(TENS.get(t) + " " + UNITS.get(u), BigDecimal.valueOf((t + 2) * 10L + u));
            }
        }
        WORDS.put("one hundred", BigDecimal.valueOf(100));
        WORDS.put("hundred", BigDecimal.valueOf(100));
        WORDS.put("a hundred", BigDecimal.valueOf(100));
        WORDS.put("a dozen", BigDecimal.valueOf(12));
    }

    /** 英文数字词（含 twenty-five 这类）。 */
    static final String EW = "(?:(?:" + String.join("|", TENS) + ")(?:[ -](?:" + String.join("|", UNITS.subList(1, 10))
            + ")\\b)?|(?:" + String.join("|", UNITS.subList(1, 20)) + ")|one hundred|a hundred|hundred|a dozen)";

    static final String ZW = "[零〇一二两俩仨三四五六七八九十百千万]{1,8}+(?:点[零一二三四五六七八九]{1,4})?";

    static final String N = "(?:" + D + "|\\b" + EW + "\\b|(?<!第)" + ZW + ")";

    static String number(String raw) {
        String s = raw.strip();
        if (!s.isEmpty() && s.charAt(0) < 128 && Character.isDigit(s.charAt(0))) {
            return new BigDecimal(s).stripTrailingZeros().toPlainString();
        }
        BigDecimal en = WORDS.get(s.replace('-', ' '));
        return en != null ? en.toPlainString() : chinese(s);
    }

    /** 数量；认不出返回 -1。 */
    static long quantity(String raw) {
        try {
            String s = raw.strip();
            if (s.isEmpty()) {
                return -1;
            }
            if (Character.isDigit(s.charAt(0)) || s.charAt(0) > 127) {
                return new BigDecimal(number(s)).longValueExact();
            }
            long total = 0;
            long part = 0;
            for (String w : s.split("[ -]+")) {
                if (w.equals("a")) {
                    continue;
                }
                long scale = w.equals("hundred") ? 100 : w.equals("thousand") ? 1000 : w.equals("dozen") ? 12 : 0;
                if (scale == 1000) {
                    total += Math.max(1, part) * 1000;
                    part = 0;
                } else if (scale > 0) {
                    part = Math.max(1, part) * scale;
                } else {
                    BigDecimal n = WORDS.get(w);
                    if (n == null) {
                        return -1;
                    }
                    part += n.longValueExact();
                }
            }
            return total + part;
        } catch (ArithmeticException | NumberFormatException e) {
            return -1;
        }
    }

    private static String chinese(String s) {
        int point = s.indexOf('点');
        if (point > 0) {
            StringBuilder sb = new StringBuilder(chinese(s.substring(0, point))).append('.');
            s.substring(point + 1).chars().forEach(c -> sb.append("零一二三四五六七八九".indexOf(c)));
            return new BigDecimal(sb.toString()).stripTrailingZeros().toPlainString();
        }
        long total = 0;
        long section = 0;
        long digit = 0;
        for (char raw : s.toCharArray()) {
            char c = raw == '两' || raw == '俩' ? '二' : raw == '仨' ? '三' : raw == '〇' ? '零' : raw;
            int d = "零一二三四五六七八九".indexOf(c);
            if (d >= 0) {
                digit = digit * (digit > 0 ? 10 : 1) + d;
                continue;
            }
            long unit = c == '十' ? 10 : c == '百' ? 100 : c == '千' ? 1000 : 10_000;
            if (unit == 10_000) {
                total += Math.max(1, section + digit) * unit;
                section = 0;
            } else {
                section += (digit == 0 ? 1 : digit) * unit;
            }
            digit = 0;
        }
        return Long.toString(total + section + digit);
    }

    // ---------------------------------------------------------------- 时长

    private static final String RANGE = "(" + N + ")(?: ?(?:-|to|or|至|到) ?(" + N + "))?";

    private static final Pattern TIME_EN = Pattern.compile(
            "(?<![\\w.])" + RANGE
                    + " ?-?(?:(business|working|work|calendar|natural|full) ?)?(workdays?|days?|weeks?|wks?|months?|hours?|hrs?|years?)\\b");

    private static final Pattern TIME_ZH = Pattern.compile(
            "(?<![月\\d.一二三四五六七八九十几])" + RANGE + "(?:个)?(工作日|工作天|自然日|天|日|周|星期|礼拜|个月|月内|小时|钟头|年)(?![多余半])");

    static final Pattern SAMPLE = Pattern.compile("\\bsampl\\w*|\\bprototyp\\w*|样");
    private static final Pattern WARRANTY = Pattern.compile("\\bwarrant\\w*|\\bguarante\\w*|质保|保修");
    private static final Pattern REPLY = Pattern.compile("\\brepl(?:y|ies)\\b|\\brespon\\w*|\\banswers?\\b|回复|答复");
    private static final Pattern SHIPPING = Pattern.compile(
            "\\bship\\w*|\\bdeliver\\w*|\\btransit\\b|\\bdispatch\\w*|\\barriv\\w*|\\bby (?:sea|air|express)\\b"
                    + "|发货|出货|到货|送达|运输|海运|空运|快递|物流");
    private static final Pattern PRODUCTION = Pattern.compile(
            "\\blead ?times?\\b|\\bproduc\\w*|\\bbulk\\b|\\bmass\\b|\\bmake\\b|\\bmanufactur\\w*|交期|货期|交货|生产|大货|制作|工期");

    private static final Pattern BULK = Pattern.compile("\\bbulk\\b|\\bmass\\b|大货");

    /** 后面是这些的不是交期一类的断言：年龄、按天数命名的商品（12-month planner、30天打卡本）。 */
    static final Pattern NOT_A_PERIOD = Pattern.compile(
            "^[ -]?(?:old\\b|and (?:up|over|older)\\b|or older\\b|\\+|(?:wall |desk |daily |weekly |undated )*(?:planners?|calendars?|diar(?:y|ies)|journals?|notebooks?|agendas?|organi[sz]ers?|challenges?)\\b)"
                    + "|^(?:的)?(?:打卡|计划本|日历|挂历|台历|周历|年历|日程本|手账)");

    private static String subject(String clause) {
        if (SAMPLE.matcher(clause).find()) {
            // 又说样品又说大货：不知道时间是哪一段的
            return BULK.matcher(clause).find() ? "GENERIC" : "SAMPLE";
        }
        if (WARRANTY.matcher(clause).find()) {
            return "WARRANTY";
        }
        if (REPLY.matcher(clause).find()) {
            return "REPLY";
        }
        if (SHIPPING.matcher(clause).find()) {
            return "SHIPPING";
        }
        return PRODUCTION.matcher(clause).find() ? "PRODUCTION" : "GENERIC";
    }

    // ---------------------------------------------------------------- 金额

    private static final String CURRENCY =
            "us ?dollars?|usd|dollars?|bucks?|cents?|eur|euros?|gbp|rmb|cny|yuan|renminbi|hkd|aud|cad|nzd|sgd|jpy|yen|mxn|inr|krw"
                    + "|美元|美金|元|块钱|人民币|欧元|英镑|港币|港元|日元";

    private static final Pattern MONEY_SYMBOL =
            Pattern.compile("(?:us|hk|ca|au|nz|[sarc])?([$€£¥]) ?(" + D + ")(?![\\d.]|k)");
    private static final Pattern MONEY_SUFFIX =
            Pattern.compile("(?<![\\w.$€£¥])(" + N + ") ?(" + CURRENCY + ")(?![a-z素件月旦宵])");
    private static final Pattern MONEY_PREFIX =
            Pattern.compile("(?<![a-z])(usd|us ?\\$|eur|gbp|rmb|cny|hkd) ?:? ?(" + D + ")(?![\\d.]|k)");

    /** 货币名（中英文）；从小分句里去掉断言之后看剩下什么时用。 */
    static final Pattern CURRENCY_WORD = Pattern.compile("\\b(?:" + CURRENCY.split("\\|美元", 2)[0] + ")\\b|[$€£¥]");

    private static final Pattern FEE_MOLD = Pattern.compile("\\btool\\w*|\\bmou?lds?\\b|开模|模具");
    private static final Pattern FEE_SHIPPING =
            Pattern.compile("\\bfreight\\b|\\bship\\w*|\\bdeliver\\w*|\\bcourier\\b|运费|邮费|快递费");
    private static final Pattern FEE_SETUP =
            Pattern.compile("\\bset-?up\\b|\\bplate\\b|\\bscreen\\b|\\bartwork\\b|版费|设计费");
    private static final Pattern FEE_DEPOSIT = Pattern.compile("\\bdeposit\\b|定金|订金|押金");
    private static final Pattern FEE_UNIT =
            Pattern.compile("\\bpric\\w*|\\beach\\b|\\bper (?:piece|unit|pc|item)\\b|单价|价格|售价|每");

    private static String fee(String clause) {
        if (SAMPLE.matcher(clause).find()) {
            return "SAMPLE";
        }
        if (FEE_MOLD.matcher(clause).find()) {
            return "MOLD";
        }
        if (FEE_SHIPPING.matcher(clause).find()) {
            return "SHIPPING";
        }
        if (FEE_SETUP.matcher(clause).find()) {
            return "SETUP";
        }
        if (FEE_DEPOSIT.matcher(clause).find()) {
            return "DEPOSIT";
        }
        return FEE_UNIT.matcher(clause).find() ? "UNIT" : "OTHER";
    }

    private static String currency(String raw) {
        return switch (raw.replace(" ", "")) {
            case "$", "us$", "usd", "usdollar", "usdollars", "dollar", "dollars", "buck", "bucks", "美元", "美金" -> "usd";
            case "¥", "rmb", "cny", "yuan", "renminbi", "元", "块钱", "人民币" -> "cny";
            case "€", "eur", "euro", "euros", "欧元" -> "eur";
            case "£", "gbp", "英镑" -> "gbp";
            default -> raw;
        };
    }

    // ---------------------------------------------------------------- 认证

    /** 认证、标准、验厂体系的名字；与普通词同形的（reach、wrap）另见 {@link #AMBIGUOUS}。 */
    static final String CERT_NAMES =
            "fda|fcc|rohs|reach|etl|ul|en ?-?71|astm(?: ?[a-z]?\\d+)?|cpsia|cpsc|cpc|ce|ukca|bsci|sedex|smeta|oeko-?tex|oekotex|lfgb|intertek|sgs|tuv|"
                    + "prop(?:osition)? ?65|iso ?-?\\d{3,5}|iso|gots|grs|rcs|fsc|ccc|3c|gs|kc|pse|wrap|bpa|epa|cosmos|haccp|gmp|ccpsa|aql";

    static final Pattern CERT_NAME = Pattern.compile("(?<![a-z0-9])(?:" + CERT_NAMES + ")(?![a-z0-9])");

    /** 小写时就是普通词：只有紧跟认证说法才算。 */
    private static final Pattern AMBIGUOUS = Pattern.compile("reach|wrap|cosmos");

    private static final Pattern CERT_FORM = Pattern.compile(
            "(certif\\w*|approv\\w*|complian\\w*|conform\\w*|compl(?:y|ies)|regist\\w*|listed|mark(?:ed|ing|s)?|tested|reports?|audit\\w*"
                    + "|证书|认证|符合|合规|标准|报告|检测|注册|通过)");

    /** reach / wrap 这类词后面紧跟认证说法。 */
    static boolean certName(String clause, Matcher m) {
        return !AMBIGUOUS.matcher(m.group()).matches()
                || clause.substring(m.end()).matches("^[ -]?(?:certif|complian|approv|标准|认证|合规|测试|检测|法规|要求).*");
    }

    private static String form(String clause) {
        Matcher m = CERT_FORM.matcher(clause);
        if (!m.find()) {
            return "NONE";
        }
        String f = m.group(1);
        if (f.startsWith("compl") || f.startsWith("conform") || f.equals("符合") || f.equals("合规") || f.equals("标准")) {
            return "COMPLIANT";
        }
        if (f.startsWith("certified") || f.equals("认证") || f.equals("通过")) {
            return "CERTIFIED";
        }
        if (f.startsWith("certif") || f.equals("证书")) {
            return "CERTIFICATE";
        }
        return f.startsWith("report") || f.equals("报告") || f.equals("检测") || f.equals("tested") ? "REPORT" : f;
    }

    // ---------------------------------------------------------------- 起订量

    static final Pattern MOQ_WORD = Pattern.compile("\\bmoqs?\\b|\\bminimum (?:order|quantity)|起订|最低订|最少订|起批|最小起");

    private static final Pattern MOQ_NUMBER = Pattern.compile("(?<![\\w.])(" + D
            + ") ?(?:pcs?|pieces?|units?|sets?|pairs?|boxes|packs?|个|件|套|只|盒|箱|双|条|张|片)?(?![\\w.]|%)");

    // ----------------------------------------------------------------

    /** 一个小分句里的断言。 */
    static List<Found> find(String clause) {
        List<Found> out = new ArrayList<>();
        String subject = subject(clause);
        Matcher m = TIME_EN.matcher(clause);
        while (m.find()) {
            String unit = m.group(4);
            boolean working = unit.startsWith("workd")
                    || (m.group(3) != null
                            && (m.group(3).startsWith("work") || m.group(3).equals("business")));
            String u = unit.startsWith("workd") || unit.startsWith("d")
                    ? working ? "wd" : "d"
                    : unit.startsWith("w") ? "w" : unit.startsWith("m") ? "mo" : unit.startsWith("h") ? "h" : "y";
            time(out, m, clause, subject, u);
        }
        m = TIME_ZH.matcher(clause);
        while (m.find()) {
            time(
                    out,
                    m,
                    clause,
                    subject,
                    switch (m.group(3)) {
                        case "工作日", "工作天" -> "wd";
                        case "周", "星期", "礼拜" -> "w";
                        case "个月", "月内" -> "mo";
                        case "小时", "钟头" -> "h";
                        case "年" -> "y";
                        default -> "d";
                    });
        }
        String fee = fee(clause);
        m = MONEY_SYMBOL.matcher(clause);
        while (m.find()) {
            money(out, m, fee, m.group(1), m.group(2));
        }
        m = MONEY_SUFFIX.matcher(clause);
        while (m.find()) {
            money(out, m, fee, m.group(2), m.group(1));
        }
        m = MONEY_PREFIX.matcher(clause);
        while (m.find()) {
            money(out, m, fee, m.group(1), m.group(2));
        }
        String form = form(clause);
        m = CERT_NAME.matcher(clause);
        while (m.find()) {
            if (certName(clause, m)) {
                out.add(new Found(
                        new Claim(Kind.CERTIFICATION, m.group().replaceAll("[ -]", "") + ":" + form),
                        m.start(),
                        m.end()));
            }
        }
        if (MOQ_WORD.matcher(clause).find()) {
            m = MOQ_NUMBER.matcher(clause);
            while (m.find()) {
                out.add(new Found(new Claim(Kind.MOQ, number(m.group(1))), m.start(), m.end()));
            }
        }
        return out;
    }

    private static void time(List<Found> out, Matcher m, String clause, String subject, String unit) {
        boolean year = unit.equals("y") && m.group(1).matches("(?:19|20)\\d\\d");
        if (year || NOT_A_PERIOD.matcher(clause.substring(m.end())).find()) {
            return;
        }
        String to = m.group(2);
        out.add(new Found(
                new Claim(Kind.TIME, subject + ":" + number(m.group(1)) + (to == null ? "" : "-" + number(to)) + unit),
                m.start(),
                m.end()));
    }

    private static void money(List<Found> out, Matcher m, String fee, String currency, String amount) {
        out.add(new Found(
                new Claim(Kind.MONEY, fee + ":" + currency(currency) + ":" + number(amount)), m.start(), m.end()));
    }
}
