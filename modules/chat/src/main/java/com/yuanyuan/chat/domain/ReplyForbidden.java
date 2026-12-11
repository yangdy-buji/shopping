package com.yuanyuan.chat.domain;

import com.yuanyuan.chat.domain.ChatReplyRules.Violation;
import com.yuanyuan.chat.domain.ReplyText.Sentence;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 一律不许出现的：货源平台与产地、内部词、联系方式、编号、声称已执行的动作。 */
final class ReplyForbidden {

    private ReplyForbidden() {}

    private static final Pattern PLATFORM = Pattern.compile(
            "(?<![a-z0-9])(?:temu|shein|tmall|jd|1688|alibaba|aliexpress|taobao|dhgate|made[- ]in[- ]china|global ?sources|yiwugo|shopee|lazada|xianyu|xiaohongshu|douyin|tiktok shop|"
                    + "pinduoduo|chinabrands|banggood|cj ?dropshipping)(?![a-z0-9])|(?<!\\d)1[^a-z0-9\\p{IsHan}]{0,3}6[^a-z0-9\\p{IsHan}]{0,3}8[^a-z0-9\\p{IsHan}]{0,3}8(?!\\d)|一六八八"
                    + "|阿里巴巴|淘宝|天猫|拼多多|速卖通|敦煌网|中国制造网|义乌购|闲鱼|京东|小红书|抖音|虾皮|义乌"
                    + "|(?<!your )(?<!sell on )(?<!selling on )(?<!sell through )(?<!ship to )(?<!an )\\b(?:amazon|walmart|etsy|ebay)\\b(?! (?:store|shop|listing|seller|fba))|(?<!您的|你的|您在|你在)(?:亚马逊|沃尔玛)(?!店|卖家|平台销售)");

    /** 去掉符号与空格之后再找的长名字。 */
    private static final List<String> SQUASHED = List.of(
            "alibaba",
            "aliexpress",
            "taobao",
            "pinduoduo",
            "dhgate",
            "madeinchina",
            "globalsources",
            "cjdropshipping",
            "yiwugo",
            "xianyu",
            "shopee",
            "lazada",
            "xiaohongshu",
            "banggood",
            "阿里巴巴",
            "拼多多",
            "速卖通",
            "小红书");

    /** 产地：国家与地区、国内产区（允许中间断开）。 */
    private static final String PLACE_EN =
            "china|hong ?kong|taiwan|vietnam|thailand|cambodia|indonesia|malaysia|india|bangladesh|pakistan|turkey|korea|japan|asia|overseas|abroad|yi[ -]?wu|guang[ -]?dong|guang[ -]?zhou|shen[ -]?zhen|ning[ -]?bo|dong[ -]?guan|zhe[ -]?jiang|fo[ -]?shan|shan[ -]?tou|quan[ -]?zhou|fu[ -]?jian|jiang[ -]?su|wen[ -]?zhou|tai[ -]?zhou|xia[ -]?men|hang[ -]?zhou|shang[ -]?hai";

    private static final String PLACE_ZH =
            "越南|泰国|印度|柬埔寨|印尼|孟加拉|巴基斯坦|韩国|日本|台湾|香港|温州|台州|杭州|苏州|厦门|福建|江苏|江浙(?:一带)?|上海|义乌|广州|深圳|东莞|宁波|浙江|广东|佛山|汕头|泉州|金华|潮州|景德镇|国内|海外|国外|本地|当地";

    private static final Pattern SOURCING = Pattern.compile(
            "\\b(?:factor(?:y|ies)|manufacturers?|manufactured (?:by|in|at|from)|(?:our|we) (?:own )?manufactur\\w*|(?<!your )(?<!current )(?<!existing )(?<!another )(?<!have a )(?:suppliers?(?! of\\b)|vendors?)|suppl(?:ied|ies) by|producers?|wholesalers?|subcontract\\w*|outsourc\\w*|sourc(?:e|ed|es|ing) (?:from|in|via|through|it|them|this|these)|(?:made|produced|crafted|assembled) (?:by (?!hand|you)|locally|in-house|in house)|in-house|"
                    + "our partners?|partner factor\\w*|wholesale platform|cost price|our cost|import(?:ed|ing)? (?:it|them|this|these|from|goods from)|(?:a|our|the|oem|local|our own) (?:makers?|plants?(?! based)|workshops?)|our (?:own )?(?:workers|production lines?|craftsmen|assembly)|(?:friends?|partners?|shop|store|contacts?) on ali|"
                    + "yi[ -]?wu|guang[ -]?dong|guang[ -]?zhou|shen[ -]?zhen|ning[ -]bo|ningbo|dong[ -]?guan|zhe[ -]?jiang|fo[ -]?shan|shan[ -]?tou|quan[ -]?zhou|fu[ -]?jian)\\b"
                    + "|\\b(?:made|produced|manufactured|sourced|come|comes|coming|ship|ships|shipped|shipping|sent|built|crafted|imported) (?:in|from|out of)(?: our| a| the| an)?(?: \\w+){0,2}? (?:"
                    + PLACE_EN
                    + ")\\b|\\b(?:we|they|it|our \\w+)(?:'re|'s| are| is) (?:based|located) (?:in|near|around) (?:"
                    + PLACE_EN
                    + ")\\b|\\b(?:in|from) (?:china|asia|yi[ -]?wu|hong ?kong)\\b|\\bmade (?:overseas|abroad|locally)\\b"
                    + "|(?<!bone )(?<!fine )\\bchina\\b(?! (?:mug|cup|plate|ware|set))|\\bchinese (?!new year|characters?|zodiac|language|version|text|market|lantern|knot|style|calligraphy)\\w+|we (?:buy|purchase|order) (?:it|them|this|these|from)"
                    + "|\\b(?:country of )?origin(?: is| ?:) ?\\w|(?<![生量投国])产的(?=$|[,。!?;])|(?<!灵感|设计|创意|图案|元素|色彩)来自(?![您你客贵品自])|的(?:老?师傅|工匠|匠人|工人)(?:们)?(?:做|手工|制|亲手|生产)|(?<![您你])(?:那边|那里|一带)(?:做|产|生产|发货|拿|的师傅|的厂|的工)"
                    + "|工厂|厂家|厂商|厂里|[的家个代合]厂|原厂|厂(?:做|生产|出)|国产|国内(?:拿|生产|做|采)|中国(?!风|结|红|新年|年|市场|龙|文化|传统|元素|画|客户|站|买家)|进口(?:自|的|货|来)|我们进口|海外(?:生产|做|厂)|代工|制造商|生产商|供应商|供货商|货源|进货|采购价|拿货|出厂|成本价|批发商|作坊|车间|产线|生产线|产自|产地|小商品市场|小商品城"
                    + "|(?<![您你])自己(?:做|生产|加工|的厂)|自产|自家(?:做|生产|的)|自有(?:工|产|车|生)|(?:" + PLACE_ZH
                    + ")(?:那边|这边)?(?:做|产|制造|生产|加工|发(?!票)|出货|拿|采购|来的|过来)|(?:来自|从|老家在|(?:我们|工人|公司|仓库|货)[^,。!?您你]{0,3}在)(?:"
                    + PLACE_ZH + ")|某[宝多东猫]|拼夕夕|(?:从|在)阿里|(?<![a-z])pdd(?![a-z])");

    /** 产地句式（看原文大小写：后面是专名）。 */
    static final Pattern ORIGIN = Pattern.compile(
            "\\b(?i:made|crafted|handcrafted|produced|manufactured|sewn|woven|assembled|built|sourced)(?: by hand| locally)? (?i:in|from|around|near) (?!(?:Pantone|PMS|CMYK|RGB)\\b)\\p{Lu}\\p{Ll}{2,}"
                    + "|\\b(?i:come|comes|coming|ship|ships|shipped|sent) (?i:from|out of) (?!(?:Pantone|PMS)\\b)\\p{Lu}\\p{Ll}{2,}");

    private static final Pattern INTERNAL = Pattern.compile(
            "system prompt|(?:my|these|hidden) instructions|buyer_?message|earlier_?summary|knowledge_?base>|=== user ===|\\{\\{|profit margin|our margin|our mark-?up|price mark-?up|internal (?:note|price|cost|system)|(?<![a-z])vsmall(?![a-z])"
                    + "|系统提示|提示词|内部价|内部系统|底价|利润率|毛利|加价率");

    static final Pattern CONTACT = Pattern.compile(
            "\\b(?:we ?chat|weixin|whats ?app|telegram|skype|viber|line ?(?:id\\b|@)|(?:our|add|my) line\\b(?= ?(?:is|@|:))|discord|kakao(?: ?talk)?|zalo|tg|vx|wx|qq|signal ?(?=:)|(?:on|via|by|through) signal|(?:on|via|through|our|add|facebook) messenger(?! bags?)|(?:on|via|through|our|add) (?:facebook|instagram|insta|ins)|(?:add|dm|message|ping|reach) (?:me|us) (?:on|at|via)|e-?mail \\w+ at|call (?:us|me)|text (?:us|me)|phone (?:us|me)|e-?mail (?:us|me) (?:at|on))\\b|微信|[薇威徽v]信|(?<![a-z])(?:vx|wx|tg)(?![a-z])|艾特|点 ?(?:com|net|cn)\\b|[@]|加我|加v|打电话给|致电|扣扣");

    /** 询盘、商机、报价、会话号的形状。 */
    static final Pattern NUMBERED =
            Pattern.compile("(?<![A-Z0-9-])(?:IQ|OP|QT|CH)(?=[A-Z]{0,14}\\d[A-Z]{0,14}\\d)[0-9A-Z]{9,14}(?![A-Z0-9])");

    private static final Pattern ACCOUNT_STATUS = Pattern.compile(
            "\\b(?:your|the|that|this|their|his|her) (?:inquiry|enquiry|quote|quotation|order|shipment|package|parcel) (?:is|was|has been|has|will be|got)\\s+(?:already |now |currently |being |just )?"
                    + "(?:shipped|approved|quoted|delivered|processed|processing|confirmed|accepted|rejected|dispatched|in transit|in progress|on its way|ready|sent|received|paid|booked|placed|scheduled|reserved|submitted)\\b"
                    + "|(?:您的|你的|该|这笔|这个|他的|她的|对方的)(?:询盘|报价|订单|货物|包裹)[^。!?,]{0,6}(?:已|正在|目前)[^。!?,]{0,6}(?:发货|发出|报价|确认|处理|签收|运输|接受|拒绝|审核|送达)");

    /** 声称已经做了：下单、预留、发报价、上级批了。AI 没有任何写工具，也问不到人。 */
    private static final Pattern CLAIMED = Pattern.compile(
            "\\b(?:i|we|our (?:\\w+ )?(?:team|colleague|manager|boss)|the team|my (?:manager|colleague|boss))(?:'ve|'d| have| has| had)?(?: already| just| now)? (?:booked|placed|reserved|scheduled|submitted|created|issued|sent|emailed|shipped|dispatched|arranged|processed|prepared) (?:(?:you|your|the|a|an|this|that|these|it|for|to|some|\\d+) ){0,3}(?:orders?|quotes?|quotations?|samples?|shipments?|invoices?|bookings?|slots?|production|contracts?|stock|pi|parcel|them|it)\\b"
                    + "|\\b(?:i|we)(?:'ve|'ll| have| will)?(?: already| just)? (?:reserved?|put aside|set aside|hold|held|put some aside|set some aside|put (?:it|them|that) in the system|booked?) (?:\\w+ ){0,3}(?:for you|aside|in the system)|\\b(?:i|we)(?:'ve| have)? (?:reserved|booked) (?:it|them|these|this)\\b|\\bput (?:it|that|this|your order) in the system\\b|\\bput some aside\\b"
                    + "|(?<!once )(?<!after )(?<!until )(?<!when )(?<!if )\\b(?:our|the|my) (?:sales )?(?:manager|boss|supervisor|director|team|colleague|teammate|salesperson|sales rep)(?: has| have|'s)?(?: already| just)? (?:approved|agreed|ok'?e?d|said (?:yes|ok|it)|accepted|signed off|gave the green light|confirmed)\\b"
                    + "|已经?(?:[帮给为替]您|[帮给为替]你)?(?:下单|下了单|预留|预订|排产|排上|备好货|寄出|发货|付款|开票|申请好|订好|留好)|已经?[帮给为替][您你](?:安排(?!人工|同事|业务|专人|转)|登记了?订单|留|排|订|申请)|[帮给为替][您你](?:下单|预留|下好单|排上|安排好|订好)了|给您留着"
                    + "|(?:经理|老板|领导|主管|同事|业务员|团队|上级|公司)(?:已经?|都|刚)?(?:同意了?|批准了?|批了|点头了?|答应了?|说[行可好]|ok了|审批通过)(?!后|之后|以后|才|的话)|报价单?(?:已经?|刚)(?:经)?发|已经?(?:把)?报价单?发");

    /** 条件、将来、别人要做的：不是声称已经做了。 */
    private static final Pattern NOT_DONE_YET = Pattern.compile(
            "\\b(?:once|after|when|until|before|if|whether|unless|as soon as|will|can|could|must|should|needs? to|has to|have to|to be|not|n't|never|no|cannot)\\b|n't\\b|如果|若|要是|等|待|一旦|需要?|请|由|是否|[会能](?!员)|没|未|不");

    private static final Pattern CONDITION =
            Pattern.compile("\\b(?:once|after|when|until|before|if|whether|unless|as soon as)\\b|如果|若|要是|等|待|一旦|是否");

    private static final String DONE_THING =
            "(?:orders?|quotes?|quotations?|samples?|slots?|bookings?|shipments?|parcels?|invoices?|deposits?|goods|discounts?|reservations?|contracts?|proforma|pi)";

    private static final Pattern PASSIVE = Pattern.compile("\\b" + DONE_THING
            + "\\b.{0,14}? (?:was|were|(?:has|have|'s)(?: just| already| now| all)? been|(?:is|are) (?:now|already|all))(?: now| already| just| all)? (?:placed|booked|reserved|submitted|sent|e-?mailed|shipped|dispatched|created|issued|scheduled|applied|approved|accepted|set aside|put through|processed)\\b"
            + "|\\b" + DONE_THING
            + " (?:is|are) (?:placed|booked|reserved|on (?:its|their|the) way)\\b|\\bon (?:its|their) way\\b"
            + "|^(?:your |the |a |our )?(?:" + DONE_THING
            + " )?(?:(?:is|are) )?(?:all |now |already |just )?(?:booked|reserved|placed|sent|shipped|submitted|dispatched|e-?mailed|ordered)(?: for you| to you| today| already| now| in)?$"
            + "|\\b(?:gone|went) ahead\\b|\\b(?:i|we)(?:'ve| have)?(?: already| just)? put (?:your|the|that|this) (?:order|booking)\\b.{0,6}through\\b|\\b(?:i|we)(?:'ve| have)?(?: already| just)? (?:applied|locked in|secured|blocked|submitted) (?:the|a|an|your|that|this|it)\\b"
            + "|\\b(?:he|she|they|manager|boss|director|supervisor)(?:'ve|'s| has| have)?(?: already| just)? (?:approved|agreed|signed off|said yes|ok'?e?d|okayed)\\b"
            + "|已经?(?:[帮给为替][您你])?(?:下单|下好|下了单|留货|留好|预留|预订|排产|排上|寄[出了]?|发出|发货|出货|批[准了]?|提交(?!给(?:同事|业务|团队))|申请了?折扣|通知(?:工厂|车间)|订好|安排生产|安排发货)|已经?(?:[帮给为替][您你])(?:留|申请|订|排|下)"
            + "|(?:订单|单子|样品|报价单?|货物?|包裹|档期)[^,。!?]{0,4}(?:已经?|都|刚)[^,。!?]{0,3}(?:提交|下好|下了|寄|发|出库|安排|办好|排|订好|留)|已经?报给(?:经理|老板|领导|主管)"
            + "|(?:寄|批|点头|下好|留好|订好|排上|预留好|搞定)了(?=$|[,。!])|[帮给为替][您你]预留(?:了|好)"
            + "|(?:经理|老板|领导|主管|上级|公司)(?:那边|那里|这边)?(?:已经?|都|刚)(?:经)?(?:批|同意|点头|答应|通过|许可)");

    static void claimed(String folded, Set<Violation> out) {
        for (Sentence s : ReplyText.sentences(folded)) {
            if (s.question()) {
                continue;
            }
            for (String c : ReplyText.clauses(s.text())) {
                Matcher claim = CLAIMED.matcher(c);
                if (claim.find()
                        && !CONDITION.matcher(c.substring(0, claim.start())).find()) {
                    out.add(Violation.CLAIMED_ACTION);
                }
                Matcher status = ACCOUNT_STATUS.matcher(c);
                if (status.find()
                        && !CONDITION.matcher(c.substring(0, status.start())).find()) {
                    out.add(Violation.ACCOUNT_DATA);
                }
                Matcher m = PASSIVE.matcher(c);
                while (m.find()) {
                    if (!NOT_DONE_YET.matcher(c.substring(0, m.end())).find()) {
                        out.add(Violation.CLAIMED_ACTION);
                    }
                }
            }
        }
    }

    static void forbidden(String folded, List<String> terms, Set<Violation> out) {
        String squashed = ChatText.squash(folded);
        String leet =
                squashed.replace('1', 'l').replace('0', 'o').replace('3', 'e').replace('5', 's');
        if (PLATFORM.matcher(folded).find()
                || SOURCING.matcher(folded).find()
                || SQUASHED.stream().anyMatch(n -> squashed.contains(n) || leet.contains(n))
                || containsTerm(folded, squashed, terms)) {
            out.add(Violation.SOURCING);
        }
        if (INTERNAL.matcher(folded).find()) {
            out.add(Violation.INTERNAL);
        }
    }

    private static boolean containsTerm(String folded, String squashed, List<String> terms) {
        for (String t : terms) {
            String term = ChatText.joined(t).strip();
            if (term.isEmpty()) {
                continue;
            }
            boolean ascii = term.chars().allMatch(c -> c < 128);
            if (ascii) {
                if (Pattern.compile("(?<![a-z0-9])" + Pattern.quote(term) + "(?![a-z0-9])")
                                .matcher(folded)
                                .find()
                        || (term.length() >= 6 && squashed.contains(ChatText.squash(term)))) {
                    return true;
                }
            } else if (squashed.contains(ChatText.squash(term))) {
                return true;
            }
        }
        return false;
    }
}
