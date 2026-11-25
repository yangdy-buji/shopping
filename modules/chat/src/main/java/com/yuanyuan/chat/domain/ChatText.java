package com.yuanyuan.chat.domain;

import java.text.Normalizer;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 检查用的文字归一（只用来看，不发给买家）：NFKC、去不可见字符与变体选择符、繁转简（商贸用字）、去 Markdown 记号、横线与引号统一、小写、
 * 去中文之间的空格、合并被拆开的字母。大写数字换成普通数字。改不动语义，只去掉会让规则看漏的写法。
 */
final class ChatText {

    /** 一一对应的繁、简字。 */
    private static final String TRADITIONAL = "價單報費運樣貨現庫認證標準檢測發關優減讓點幾個週後內當從這種與為對應廠產進採購寶裡義東廣聯繫電話郵網鏈結號碼圖實際規歐國環無機級醫療資質"
            + "齊備倉隨時馬並還請問說訂買賣賬帳稅匯幣圓萬億兩雙節聖誕禮開學業專經營戶須書寫確條約終總計劃設製複壓織綿絲紙顏寬長圍體積層張輕壞處給會們來過達獲擁歡門間題額頭樂華夠麼嗎讚賀貴賤"
            + "貼補償贈責擔險極較輸遞遠鐵鋅銅鋁釘鏡陳陸陽雜難靜響順預領養驚鮮麗齡龍黃藍綠紅褲襯衛術課調談論護變讀豐畫異盡監盤礦範築籤簽糧純細組絕統維綜緊線練縮績繼續羅職聲肅腦膠臺舊藝藥蘋虛蟲"
            + "裝貸購闆銷鎖錢鈔銀針鍵鏈閒閃陣陰隊隱隨嚴鹽廳雲電霧靈顆類顧風飛飯飲餅館驗騰魚鳥麥鬆鬧齒嘗嚐夥傳價塊隻係衹鐘鍾滿";

    private static final String SIMPLIFIED = "价单报费运样货现库认证标准检测发关优减让点几个周后内当从这种与为对应厂产进采购宝里义东广联系电话邮网链结号码图实际规欧国环无机级医疗资质"
            + "齐备仓随时马并还请问说订买卖账账税汇币圆万亿两双节圣诞礼开学业专经营户须书写确条约终总计划设制复压织绵丝纸颜宽长围体积层张轻坏处给会们来过达获拥欢门间题额头乐华够么吗赞贺贵贱"
            + "贴补偿赠责担险极较输递远铁锌铜铝钉镜陈陆阳杂难静响顺预领养惊鲜丽龄龙黄蓝绿红裤衬卫术课调谈论护变读丰画异尽监盘矿范筑签签粮纯细组绝统维综紧线练缩绩继续罗职声肃脑胶台旧艺药苹虚虫"
            + "装贷购板销锁钱钞银针键链闲闪阵阴队隐随严盐厅云电雾灵颗类顾风飞饭饮饼馆验腾鱼鸟麦松闹齿尝尝伙传价块只系只钟钟满";

    private static final Map<Character, Character> SIMPLE = new HashMap<>();

    static {
        for (int i = 0; i < TRADITIONAL.length(); i++) {
            SIMPLE.put(TRADITIONAL.charAt(i), SIMPLIFIED.charAt(i));
        }
    }

    private static final Pattern INVISIBLE =
            Pattern.compile("[\\p{Cf}\\uFE00-\\uFE0F\\u20E3\\u034F\\u115F\\u1160\\u3164]|[\\x{E0100}-\\x{E01EF}]");

    private static final Pattern SPACE = Pattern.compile("[\\p{Z}\\t\\x0B\\f\\r]+");

    private static final String HAN = "\\p{IsHan}";

    /** 中文字之间、中文与数字之间的空白。 */
    private static final Pattern HAN_GAP =
            Pattern.compile("(?<=[" + HAN + "])\\s+(?=[" + HAN + "0-9])|(?<=[0-9])\\s+(?=[" + HAN + "])");

    private static final Pattern SPACED_LETTERS =
            Pattern.compile("(?<![a-z0-9])(?:[a-z0-9] ){3,40}[a-z0-9](?![a-z0-9])");

    private static final Pattern ACRONYM = Pattern.compile("(?<![a-z0-9])(?:[a-z]\\.){2,8}(?:[a-z](?![a-z]))?");

    private static final Pattern THOUSANDS = Pattern.compile("(?<=\\d),(?=\\d{3}(?!\\d))");

    /** 大写数字：连着两个以上，或后面就是量词时才当数字（“收拾”“陆运”不算）。 */
    private static final String FORMAL = "壹贰貳叁叄肆伍陆陸柒捌玖拾佰仟";

    private static final String FORMAL_PLAIN = "一二二三三四五六六七八九十百千";

    private static final Pattern FORMAL_NUMBER =
            Pattern.compile("[" + FORMAL + "]{2,}|[" + FORMAL + "](?=[万元块角毛天日周月年折美刀个件])");

    private ChatText() {}

    /** 逐行：换行保留，之后当分句符。 */
    static String lines(String raw) {
        return fold(raw);
    }

    /** 换行当空格：跨行拆开的写法也看得到。 */
    static String joined(String raw) {
        return fold(raw.replaceAll("[\\r\\n\\u2028\\u2029\\u0085]+", " "));
    }

    private static String fold(String raw) {
        String s = INVISIBLE
                .matcher(Normalizer.normalize(raw, Normalizer.Form.NFKC))
                .replaceAll("");
        s = formal(simplify(s)).toLowerCase(Locale.ROOT);
        s = s.replaceAll("[\\u2028\\u2029\\u0085\\r]", "\n");
        s = s.replaceAll("[‘’ʼ`´]", "'").replaceAll("[“”「」『』]", "\"").replaceAll("[‐-―−~〜]", "-");
        // 量词符号在去 Markdown 之前换掉：30*40 cm
        s = s.replaceAll("(?<=\\d) ?[*×] ?(?=\\d)", "x");
        s = s.replaceAll("[*_#>|\\\\]", "");
        s = SPACE.matcher(s).replaceAll(" ");
        s = HAN_GAP.matcher(s).replaceAll("");
        s = collapse(ACRONYM, s, "[.]");
        s = collapse(SPACED_LETTERS, s, " ");
        return THOUSANDS.matcher(s).replaceAll("");
    }

    private static String collapse(Pattern p, String s, String drop) {
        Matcher m = p.matcher(s);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(sb, Matcher.quoteReplacement(m.group().replaceAll(drop, "")));
        }
        return m.appendTail(sb).toString();
    }

    private static String formal(String s) {
        return FORMAL_NUMBER.matcher(s).replaceAll(r -> {
            StringBuilder sb = new StringBuilder();
            r.group().chars().forEach(c -> sb.append(FORMAL_PLAIN.charAt(FORMAL.indexOf(c))));
            return sb.toString();
        });
    }

    static String simplify(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            sb.append(SIMPLE.getOrDefault(s.charAt(i), s.charAt(i)));
        }
        return sb.toString();
    }

    /** 只留字母、数字与汉字（平台名的拆写、夹符号写法）。 */
    static String squash(String folded) {
        return folded.replaceAll("[^a-z0-9" + HAN + "]", "");
    }
}
