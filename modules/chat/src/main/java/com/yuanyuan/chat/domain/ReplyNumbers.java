package com.yuanyuan.chat.domain;

import java.util.List;
import java.util.regex.Pattern;

/** 数字规则：每个数字要么紧跟允许的单位，要么是有依据的断言，否则算没来历。 */
final class ReplyNumbers {

    private ReplyNumbers() {}

    static final String BIG_WORD =
            "(?:two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety|hundred|thousand|million|dozen)";

    private static final String ADJECTIVE =
            "(?:different|available|standard|main|custom|print|spot|pantone|basic|short|quick|small|large|extra|full|common|popular|simple|key|solid|metallic|separate|[a-z]{3,12}ed|[a-z]+-[a-z]+)";

    /** 计件的：只能是整数。 */
    private static final String COUNT =
            "(?:pcs?|pieces?|units?|sets?|items?|pairs?|packs?|boxes|box|bags?|pins?|mugs?|totes?|cartons?|rolls?|sheets?|pages?|colou?rs?|styles?|designs?|sizes?|layers?|pockets?|sides?|sided|ply|options?|types?|kinds?|shapes?|finishes|materials?|questions?|steps?|things|details|notebooks?|notepads?|keychains?|keyrings?|candles?|stickers?|badges?|magnets?|ornaments?|shirts|t-shirts|tees|hoodies|caps|hats|bottles?|tumblers?|cups?|glasses|cards?|labels?|ribbons?|balloons?|banners?|pens|pencils|planners|calendars|posters?|patches|coasters?|lanyards?|pouches|baskets?|jars|tins|toys|plushies|socks|scarves|towels|blankets|umbrellas|gifts|favou?rs|orders?|files|photos|pictures|lines|stores?|locations|trays?|plates?|spoons?|bowls?|charms?|frames?|figures?|countries|"
                    + "ways?|logos?|positions?|panels?|themes?|collections?|categories|products?|people|guests?|employees)(?![a-z0-9])";

    /** 量出来的。 */
    private static final String MEASURE =
            "(?:cm|mm|m|inch(?:es)?|in(?! ?stock)(?! hand)(?! \\w)|ft|feet|kg|kgs|g|grams?|gsm|mg|lbs?|oz|ounces?|ml|l|liters?|litres?|°c|℃|dpi|px|t)(?![a-z0-9])";

    private static final String UNIT_ZH =
            "(?:个(?![月工星礼半季小点])|件|款|色|种|层|寸|套|箱|只(?!要|需)|张|片|条|卷|包(?!邮)|盒|支|双|页|面|克|千克|公斤|斤|厘米|毫米|英寸|盎司|安|毫升|升|米|码|岁|度|位|人|项|步|处|组|枚|副|本|大类|类|对(?!您))";

    private static final String NUM = "(?:" + ChatClaims.D + "|\\b" + ChatClaims.EW + "\\b)";

    private static final String INT = "(?:\\d{1,12}+(?!\\.\\d)|\\b" + ChatClaims.EW + "\\b)";

    private static final String COUNT_ZH =
            "(?:个(?![月工星礼半季小点])|件|款|色|种|层|套|箱|只(?!要|需)|张|片|条|卷|包(?!邮)|盒|支|双|页|面|岁|位|人|项|步|处|组|枚|副|本|大类|类|对(?!您))";

    private static final String MEASURE_ZH = "(?:寸|克|千克|公斤|斤|厘米|毫米|英寸|盎司|安|毫升|升|米|码|度)";

    /** 允许的数字写法：先整段去掉，剩下还有数字就是没来历的。 */
    private static final List<Pattern> OK_NUMBERS = List.of(
            // 按天数命名的商品、年龄
            Pattern.compile(
                    "(?<![\\w.])" + ChatClaims.D
                            + "[ -]?(?:days?|weeks?|months?|years?)(?:[ -](?:old|and up|or older|(?:[a-z]+ )?(?:planners?|calendars?|diar(?:y|ies)|journals?|notebooks?|agendas?|organi[sz]ers?|challenges?)))"),
            Pattern.compile("(?<![\\d.])" + ChatClaims.D + "天(?:的)?(?:打卡|计划本|日历|挂历|台历|手账)"),
            // 尺寸与区间：10 x 15 cm、180-220 gsm、2.5 mm
            Pattern.compile("(?<![\\w.])" + NUM + "(?: ?(?:x|-|to|or|by|and) ?" + NUM + "){0,3} ?-?(?:" + ADJECTIVE
                    + " ){0,2}" + MEASURE),
            Pattern.compile("(?<![\\w.])" + INT + "(?: ?(?:x|-|to|or|by|and) ?" + INT + "){0,3} ?-?(?:" + ADJECTIVE
                    + " ){0,2}" + COUNT),
            Pattern.compile(
                    "(?<![\\w.])" + ChatClaims.D + "(?:(?:x|-|到|至)" + ChatClaims.D + "){0,3}(?:多)?" + MEASURE_ZH),
            Pattern.compile("(?<![\\w.])\\d{1,12}+(?!\\.)(?:(?:x|-|到|至)\\d{1,12}+(?!\\.)){0,3}(?:多)?" + COUNT_ZH),
            // 材质百分比
            Pattern.compile(
                    "(?<![\\w.])" + ChatClaims.D
                            + "% ?(?:pure |recycled |combed |organic )?(?:cotton|polyester|wool|silk|linen|bamboo|acrylic|nylon|spandex|rayon|viscose|leather|hemp|cashmere|paper|wood|soy)\\b"),
            Pattern.compile("(?<![\\w.])" + ChatClaims.D + "% ?(?:纯|精梳|再生)?(?:棉|涤|羊毛|真丝|亚麻|竹纤维|腈纶|尼龙|氨纶|粘胶|皮|纸|大豆蜡)"),
            // 年龄
            Pattern.compile("\\bage[sd]? ?(?:from )?" + ChatClaims.D + "(?:-" + ChatClaims.D
                    + ")?(?: years?)? ?(?:\\+|up|older)?"),
            // 年款
            Pattern.compile(
                    "\\bsince (?:19|20)\\d\\d\\b|\\b20\\d\\d (?:collection|series|style|edition|range)\\b|\\b20\\d\\d年?(?:新款|款|系列)"),
            // 纸张、尺码、维度、印刷、步骤
            Pattern.compile(
                    "(?<![\\w.])(?:a[2-6]|(?:潘通|pms) ?\\d{2,4} ?[cu]?(?:号|色)?|b2b|b2c|[2-5]xl|[23]d|[1-8]c|pms ?\\d{2,4} ?[cu]?|pantone ?\\d{2,4} ?[cu]?|rgb|360)(?![\\w.%])"),
            Pattern.compile("\\bsteps? \\d{1,2}\\b"),
            // 起订量以外的“起订”由断言核对，这里只放行货号占位
            Pattern.compile("itemref"));

    private static final Pattern ANY_DIGIT = Pattern.compile("\\p{Nd}|\\p{No}|\\p{Nl}");

    /** 英文数字词：后面跟着数、量价的说法或到头了才算数字断言（“these two are popular”不算）。 */
    private static final Pattern NUMBER_WORD =
            Pattern.compile("(?<!these |those |the |of |one or |or )\\b" + BIG_WORD + "(?:ish)?\\b(?= ?-?(?:" + BIG_WORD
                    + "|one|an?|per|each|apiece|and a|(?:to|or) " + BIG_WORD
                    + "(?= (?:per|each|an?|apiece|days?|weeks?|months?|hours?|percent|dollars?)\\b|\\s*$)|point|flat|even|only|off|percent|quid|grand|bucks?|k|dollars?|cents?|euros?|days?|weeks?|wks?|months?|hours?|years?|ish|something)\\b| ?[%$€£/]|\\s*$)"
                    + "|\\bone (?:hundred|thousand|million)\\b|\\b(?:starts?|begins?) (?:with|at) (?:an? )?" + BIG_WORD
                    + "\\b|\\bhalf (?:an? |the )?(?:day|week|month|year|price|dollar)\\b");

    private static final Pattern HAN_NUMBER = Pattern.compile(
            "(?:(?<!第)[零〇一二两俩仨三四五六七八九十百千万]{1,8}|几|数十|数百)(?:多|来|余|几|个)?半?(?:天(?!然)|日(?!元|本|常|期|程|历|用)|周(?!边|岁)|星期|礼拜|月|旬|年(?!轻)|季|小时|钟头|分钟|元(?!素)|块(?!儿)|毛(?!巾|绒|毡|线|衣)|角(?!色|度|落)|刀(?!具|模)|美(?!观|式|术|好)|欧(?!式|洲)|镑|折(?!叠|页|扇)|成(?!品|分|本|为|套)|个点|号(?!码)|%)"
                    + "|[零一二两三四五六七八九十百千万]点[零一二三四五六七八九]"
                    + "|[一二两三四五六七八九][十百千万]{1,3}[零一二两三四五六七八九十百千万]{0,6}(?!" + UNIT_ZH
                    + ")|[零〇一二两俩仨三四五六七八九十百千万]{1,6}(?:到|至|-)[零〇一二两俩仨三四五六七八九十百千万]{1,6}(?!" + UNIT_ZH
                    + ")|(?<![一])[二两三四五六七八九十百千]{1,4}(?:个)?(?:左右|上下)");

    /** 价格词后面紧跟一个数：后面带什么单位都是报价。 */
    private static final Pattern PRICE_IS = Pattern.compile(
            "\\b(?:prices?|costs?|rates?|fees?|charges?)\\b(?: is| are| was| of| at| comes? to| will be| would be| about| around| only| just| ?:)* ?(?:"
                    + ChatClaims.D + "|" + BIG_WORD + "\\b)"
                    + "|(?:价格?|单价|总价|费用|总共|一共)(?:是|为|大概|大约|约|在|只要|只|才|:)* ?(?:\\d|[一二两三四五六七八九十百千])");

    static boolean unaccounted(String clause) {
        if (PRICE_IS.matcher(clause).find()) {
            return true;
        }
        String s = clause;
        for (Pattern p : OK_NUMBERS) {
            s = p.matcher(s).replaceAll(" ");
        }
        return ANY_DIGIT.matcher(s).find()
                || NUMBER_WORD.matcher(s).find()
                || HAN_NUMBER.matcher(s).find();
    }
}
