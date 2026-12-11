package com.yuanyuan.chat.domain;

import com.yuanyuan.chat.domain.ChatClaims.Found;
import com.yuanyuan.chat.domain.ChatClaims.Kind;
import com.yuanyuan.chat.domain.ChatReplyRules.Violation;
import com.yuanyuan.chat.domain.ReplyText.Sentence;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 断言规则：金额、时长、库存、认证、起订量的明示说法要有依据，“需确认”与问买家的话放行。 */
final class ReplyAssertions {

    private ReplyAssertions() {}

    // ---------------------------------------------------------------- 放行的说法

    /** 提示词要求的说法：取决于、需确认、无法确认、是否。只放行所在的小分句。 */
    private static final Pattern DEFERS = Pattern.compile(
            "\\b(?:depend(?:s|ing|ent)?(?: up)? ?on|depends|var(?:y|ies) (?:by|with|depending)|differs? (?:by|from|between|across|per)|^(?:and )?if you (?:need|require|want)\\b|(?:don't|do not) know\\b|based on|subject to)\\b|\\bwhether\\b(?! (?:you|it'?s|now|retail))"
                    + "|\\b(?:need|needs|require|requires|requiring)\\b.{0,30}\\bconfirm\\w*|\\b(?:must|should|will|would|can|to|needs?|has|have)(?: to)? be (?:confirmed|checked|verified|quoted|reviewed|advised)\\b"
                    + "|\\b(?:team|teammates?|colleagues?|sales\\w*|reps?|specialists?|staff|someone|we|i) (?:(?:will|would|can|could|must|may|need(?:s)? to|ha(?:s|ve) to|is|are)(?: first| need to)? )?(?:to )?(?:check|confirm|verify|verifying|checking|confirming|review|look into|clarify)\\b"
                    + "|\\b(?:can ?not|can't|unable to|not able to|couldn't|could not|won't be able to)\\b.{0,16}\\b(?:confirm|promise|guarantee|say|state|check|see|verify|quote|share|provide|give|commit|tell|know|comment)\\b"
                    + "|\\b(?:don't|do not|doesn't|does not|have no|without) (?:have |currently have )?(?:any |the |that |live |exact )?(?:\\w+ ){0,3}(?:information|info|details?|data|access)\\b|\\bnot sure\\b"
                    + "|\\b(?:confirm|check|verify|verified|confirmed|checked)\\w*(?: \\w+){0,4} in writing\\b|\\bplease (?:share|tell|let|send|specify|describe|mention)\\b|^(?:please |kindly )?(?:tell (?:me|us)|let (?:me|us) know)\\b"
                    + "|取决于|要看|[看视].{1,12}(?:而定|情况)|而定|根据.{1,16}(?:确定|确认|而定|评估)"
                    + "|[需由让请待等].{0,8}(?:确认|核实|核对|查询|评估|报价|答复|回复|跟进)|书面(?:确认|报价|告知|答复)|以.{1,14}为准"
                    + "|(?<!无论|不管)(?:是否|有没有|能否)|无法|不能(?!再)|没法|没办法|不便|不清楚|不确定|不了解|没有.{0,6}(?:信息|资料|数据)|请(?:告诉|提供|补充|说明|问)|麻烦.{0,6}(?:告诉|提供|说)|[哪什]么|哪[些种个]");

    /** 问买家的小分句。 */
    private static final Pattern ASKS = Pattern.compile(
            "\\b(?:do|does|are|is|will|would|could|can|may|have|did) (?:you|your)\\b|\\b(?:which|what|when|where|how (?:many|much|soon))\\b|[您你吗呢]|贵司|请问");

    private static boolean defers(String clause, boolean question) {
        return DEFERS.matcher(clause).find()
                || (question && ASKS.matcher(clause).find());
    }

    // ---------------------------------------------------------------- 明示的说法

    private static final String QTY_ZH = "\\d{1,9}|[一二两三四五六七八九十百千万]{1,6}";

    private static final Pattern FREE = Pattern.compile(
            "\\b(?:is|are|it's) on us\\b|\\bcosts? (?:you )?nothing\\b|\\bfor nothing\\b|\\b(?:gratis|complimentary|free of (?:charge|cost)|(?:at |for )?(?:no|zero|without) (?:any )?(?:extra |additional |added )?(?:cost|charge)|on the house|waiv(?:e|es|ed|ing))\\b"
                    + "|\\bno (?:\\w+ )?(?:fees?|charges?|cost)\\b|(?<!lead|bpa|toxin|cruelty|gluten|sugar|acid|chlorine|phthalate|nickel|smoke|odou?r|scent|fragrance|wrinkle|latex|hands|lint|stress|hassle|worry|royalty|paraben|cadmium|tax|duty|feel)(?<![-])(?<!\\bfeel )(?<!\\bbe )(?<!\\blead )(?<!\\bbpa )\\bfree\\b(?![- ]?(?:form|text|style|standing|hand|size|shape|fall))"
                    + "|\\b(?:not|n't) (?:charge|pay|cost)\\b"
                    + "|\\b(?:shipping|freight|courier|delivery)(?: cost| fee)? (?:is |are )?(?:included|covered|on us|on me)\\b|\\bwe (?:cover|pay|absorb)(?: for)?(?: the| your)? (?:shipping|freight|courier|postage)\\b|\\b(?:fees?|costs?|charges?|payment) (?:is|are) not (?:required|charged|needed|applied)\\b|\\b(?:don't|do not) (?:charge|need to pay)\\b"
                    + "|全包(?![边围裹覆])|我们包(?![装边含括裹])|不收(?:钱|取?任何|一分)|0费用|免[^,。]{0,4}费|运费(?:我们)?包|免费|免单|免[样运邮打]|全免|包邮|包运费|含运费|运费(?:由?我们|我方|我司)|赠送|白送|赠品|送您|不要钱|不花钱|不?[用需]?不?[用需要收]付?费(?<=[不无免].{1,4})|(?:不|无需|不用|没有|不另|免)收?.{0,4}费用?(?=$|[,。!]|的)|零元|0元|我们承担|我方承担");

    private static final Pattern DISCOUNT = Pattern.compile("\\b(?:" + ChatClaims.EW
            + "|\\d+(?:\\.\\d+)?) ?(?:%|percent|per cent)(?: ?(?:off|less|lower|discount|cheaper))?\\b(?= ?(?:off|less|lower|discount|cheaper|price|reduc))|\\bhalf[- ]?(?:price|off)\\b|\\bbogo\\b|\\bbuy \\w+ get\\b"
            + "|半价|对折|买.{1,4}[送赠]|[0-9一二两三四五六七八九]{1,3}折(?![叠页扇痕伞边线])|让.{0,3}个?点|[0-9一二两三四五六七八九十]个点|打个?折|折扣价");

    private static final String MONTH_NAMES =
            "january|february|march|april|may|june|july|august|september|october|november|december";

    private static final String UNIT_OF_TIME = "(?:day|week|month|quarter|fortnight|hour|workday)s?";

    private static final Pattern DATE = Pattern.compile(
            "\\b(?:by|before|until|till|on|from|after|mid|late|early|end of|around|in time for)[ -](?:(?:the|end of|this|next|late|early|mid)[ -])*(?:january|february|march|april|(?:may(?= \\d| \\w*day))|june|july|august|september|october|november|december|jan|feb|apr|jun|jul|aug|sept|oct|nov|dec)\\b(?! (?:be|need|vary|also|not|take|differ))"
                    + "|\\b(?:on|by|before|until|this|next|every) (?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)\\b|\\b(?:by|before|until|till|in time for|ahead of|arrives? for|here for)(?: the)?(?: this| next)? (?:christmas|xmas|halloween|thanksgiving|easter|new year|valentine'?s?(?: day)?|black friday|mother'?s day|father'?s day|chinese new year|spring festival|the holidays?|diwali)\\b"
                    + "|\\b(?:next|this coming|the coming) (?:week|month|quarter|weekend)\\b|\\bby (?:the )?(?:end of|\\d)|\\bend of (?:the |this |next )?(?:week|month|quarter|year)\\b|\\bwithin (?:the |this )?"
                    + UNIT_OF_TIME + "\\b"
                    + "|\\b(?:on|by|before|around|until|till) the (?:first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth|eleventh|twelfth|thirteenth|fourteenth|fifteenth|sixteenth|seventeenth|eighteenth|nineteenth|twentieth|twenty[- ]\\w+|thirtieth|thirty[- ]first|\\d{1,2}(?:st|nd|rd|th))(?=\\s*$| of (?:the|this|next)? ?(?:month|"
                    + MONTH_NAMES + ")| (?:we|it|they|you|our|your)\\b)"
                    + "|\\b(?:tomorrow|tonight|overnight|same[- ]day|next[- ]day)\\b"
                    + "|\\b(?:in|within|about|around|under|just|only|takes?|roughly|than|nearly|almost)(?: just| only| about| under| roughly)? (?:an?|one|half an?) "
                    + UNIT_OF_TIME
                    + "\\b|\\bquarters? of an? (?:month|week|day|year)\\b|\\ban? (?:day|week|month) or (?:so|two)\\b|^an? (?:day|week|month)\\b"
                    + "|\\b(?:couple|few|several|handful)(?: of)? (?:business |working )?" + UNIT_OF_TIME
                    + "\\b|\\bfortnight\\b|\\bsennights?\\b|\\bhalf (?:an? |the )?(?:month|day|week)\\b|\\bq[1-4]\\b"
                    + "|\\b(?:ship|send|deliver|dispatch|start|leave|go out)\\w*\\b.{0,20}\\b(?:immediately|right away|at once|today|asap|instantly)\\b|\\b(?:immediate|instant|prompt) (?:shipment|shipping|dispatch|delivery)\\b|^asap$"
                    + "|[下这本上]个?(?:周|月|星期|礼拜)(?!期)|(?:周|星期|礼拜)[一二三四五六日末天](?!年)|月[底初内](?!部)|年[底内]|今晚|今夜|明天|明日|明早|明儿|后天|次日|隔天|隔日|当[天日场](?=[就即能可发出寄到])|(?:今天|今日)(?=就?[能可发出寄到])"
                    + "|(?:端午|中秋|国庆|圣诞|元旦|春节|过年|新年|开学|暑假|感恩节|万圣节|双十[一二]|双1[12]|黑五|五一|十一|节)节?(?:之前|以前|前)|年前|开春"
                    + "|(?:马上|立刻|立即|随时|即)(?:就)?(?:能|可以?)?(?:发货?|出货|寄出|走货|出(?!现|色|图|样|效))|小?半个?(?:月|天|年|星期|礼拜)|个把(?:月|星期|礼拜|小时|钟头)|仨月");

    private static final Pattern VAGUE_MONEY = Pattern.compile(
            "\\b(?:an?|one|few|couple of|couple|under|single[- ]digit|single|double[- ]digit|half an?|some|about|roughly) (?:us |single )?(?:dollars?|bucks?|euros?|pounds?|quid|cents?|pence|dimes?|grand)\\b"
                    + "|\\b(?:fiver|tenner|quid|bucks?)\\b|\\ba nickel\\b(?! ?(?:plat|finish|col|tone|free|base|lapel))|\\bk? ?(?:usd|rmb)\\b(?= ?(?:each|apiece|per))|\\b(?:single|double)[- ]digits?\\b"
                    + "|[块毛]把钱?|\\b(?:" + ChatClaims.EW + ") ?[毛块元]|几[块毛]|[一两]美[元金分]|单价.{0,3}[一二两三四五六七八九十]");

    private static final Pattern STOCK = Pattern.compile(
            "\\b(?:in|out of|from|ready)[ -]?stock\\b|\\bwe (?:\\w+ )?stock\\b|\\bavailable ?: ?(?:" + ChatClaims.D
                    + "|yes|now)|\\b(?:on|from) (?:our|the) shel(?:f|ves)\\b|\\bwe have (?:" + ReplyNumbers.BIG_WORD
                    + " ?){1,3}(?:pcs|pieces|units|sets)\\b|"
                    + "\\bstocked\\b|\\bstock(?: is| are)?:? ?(?:ready|yes|available|plenty|ok|full|limited|low)\\b|\\b(?:have|has|keep|keeps|hold|holds|got|carry) (?:\\w+ ){0,2}(?:stock|inventory)\\b|\\b(?:stock|inventory)(?: level)?(?: is|:)? ?\\d"
                    + "|\\b(?:sold out|back-?ordere?d?|restock\\w*|on hand)\\b|\\b(?:in|from) (?:our|the) (?:\\w+ )?warehouse\\b|\\bready(?: now)? to (?:ship|go out|dispatch)\\b|\\bavailable (?:now|today|immediately|right away|right now|to ship|in bulk|in (?:large|any|every) quantit\\w+|for immediate)\\b"
                    + "|\\b\\d+ (?:pcs|pieces|units|sets) (?:ready|available|left|remaining|in)\\b|\\b(?:have|got) \\d+ (?:pcs|pieces|units|sets)\\b|\\b(?:item|product|it|this|one|color|colour|size) is(?: currently| now)? (?:not|un)[ ]?available\\b|\\bwe (?:currently )?have (?:\\w+ )?(?:pieces|units) (?:ready|available)\\b|\\bthere are \\d+ left\\b"
                    + "|仓(?:里|库|内).{0,3}有|库里|有(?:" + QTY_ZH
                    + ")[个件只套](?:可以?发|能发|现成|在库)|常年有(?!活动|需求|展)|现货|有货|没货|无货|缺货|断货|售罄|备货(?:充足|足|很多)|库存.{0,4}(?:充足|充裕|足|有|为|是|:|够|\\d|[一二两三四五六七八九十百千万])|[有足].{0,4}库存|常备|存货|在库|库里|仓库里?.{0,3}有|随时(?:可以?|能)?发|货[很挺真]?[足多够]|随到随发|现成的|[有剩]\\d+[件个只套]|还剩");

    private static final Pattern CERT = Pattern.compile(
            "\\b(?:certified|certifications?|certificates?|certify|certs?|complian(?:t|ce)|compl(?:y|ies|ied)|accredited|audited|food[- ]?(?:grade|safe|contact)|non-?toxic|not toxic|child-?safe|kid-?safe|hypoallergenic|antibacterial|organic certified)\\b"
                    + "|\\b(?:bpa|lead|phthalate|cadmium|formaldehyde|toxin|chemical)s?[- ]free\\b|\\b(?:safety|lab|compliance|quality) (?:test(?:s|ing|ed)?|reports?|results?)\\b|\\btest(?:ing)? reports?\\b|\\btested (?:for|by|to|and)\\b"
                    + "|\\b(?:meets?|pass(?:es|ed)?|conforms?|satisf(?:y|ies)|approved (?:by|for)).{0,30}\\b(?:standards?|regulations?|rules|safety|laws?|certification)\\b|\\blegal(?:ly)? (?:for sale|to sell)\\b|\\bregistered with\\b"
                    + "|(?:认证|证书)(?!方面|要求|需求|问题|信息)|质检|(?:检测|检验|测试)(?:报告)|(?:通过|过)了?.{0,8}(?:检测|检验|测试)|过检|符合.{0,10}(?:标准|法规|规定)|合规|食品级|食品接触|医用级|医疗级|无毒|无铅|不含铅|无害|[零0]甲醛|没有甲醛|无甲醛");

    private static final String QTY = "(?:\\d{1,9}|(?:" + ReplyNumbers.BIG_WORD + "[ -]?){1,3}|one hundred|a hundred)";

    private static final String PIECES = "(?:pcs?|pieces?|units?|sets?|items?)";

    /** 起订量带数字的说法：数字须是公开的起订量。 */
    private static final Pattern MOQ_IS = Pattern.compile(
            "\\b(?:moq|min(?:imum)?(?: order)?(?: quantity| qty)?)(?: is| of| starts?| begins?| from| at| would be| can be|:| just| only)* ("
                    + QTY + ") ?(?:" + PIECES + "\\b|$)"
                    + "|(?:起订|起批|起做|最低订|最低|最少|起步)(?:量|数量)?[^,。0-9零一二两三四五六七八九十百千]{0,6}(" + QTY_ZH
                    + ") ?(?:个|件|套|只|pcs|$)"
                    + "|(" + QTY_ZH + ") ?(?:个|件|套|只|pcs)(?:以上)?(?:起订|起做|起批|起订量|起$)|(?:降到|低到|放到)(" + QTY_ZH
                    + ") ?(?:个|件|套|只)");

    /** 多少就能做：数字不低于所引商品公开的起订量才行。 */
    private static final Pattern MOQ_ENOUGH = Pattern.compile(
            "\\b(?:can|could|may|to) (?:start|begin|order|buy|do|make|accept|produce|take)(?: (?:from|at|with|just|only|as few as|as little as|even|an order of|orders? (?:of|from)))* ("
                    + QTY + ") ?" + PIECES + "\\b"
                    + "|\\b(?:only|just) need (" + QTY + ") ?" + PIECES + "\\b|\\bstart(?:s|ing)? (?:from|at) (" + QTY
                    + ") ?" + PIECES + "\\b"
                    + "|\\b(" + QTY + ") ?" + PIECES
                    + " (?:is|are|would be|will be) (?:enough|fine|ok|okay|possible|sufficient|acceptable)\\b|\\bas (?:few|low|little) as ("
                    + QTY + ")"
                    + "|\\bwe accept (" + QTY + ") ?" + PIECES + "\\b|(" + QTY_ZH
                    + ") ?(?:个|件|套|只|pcs)(?:就|即|也|都)(?:可以?|能|行|够|接|做)");

    /** 不限起订一类：没有数字也是起订量断言。 */
    private static final Pattern MOQ = Pattern.compile(
            "\\bno (?:moq|minimum)s?\\b|\\b(?:moq|minimum(?: order)?(?: quantity)?) (?:is|are|can be|could be|may be) (?:\\w+ )?(?:flexible|lower|lowered|negotiable|waived|low|small|reduced)\\b|\\b(?:lower|flexible|reduced|negotiable) (?:moq|minimum)s?\\b|\\bmoq ?: ?(?:flexible|none|low|any)\\b|\\bany (?:quantity|amount) (?:is|works|will|can)\\b"
                    + "|\\b(?:start|order|begin|buy|sample)(?:ing)? (?:from|at|with|of|as few as|as low as)? ?(?:just |only |as few as |as low as |even )*(?:one|1|a single|a handful)\\b(?: piece| pc| unit| pcs)?|\\b(?:a|one) single (?:piece|unit|pc)\\b|\\bas (?:few|low|little) as\\b"
                    + "|(?:不限|没有|无|零|免).{0,2}(?:起订|起批|最低订)|起订量?.{0,4}(?:低一?[些点]|灵活|可以?谈|随意|不限|没有要求)|(?:不限|没有限制?)数量|数量(?:不限|随意)|多少都|一个(?:起|就|也|都)(?:能|可|订|做|行|卖)?|[一单1]个?件?起(?:订|做|批)");

    // ---------------------------------------------------------------- 判定

    private static final Pattern CERT_NAMES_ONLY = Pattern.compile(
            "(?:" + ChatClaims.CERT_NAMES + ")(?:(?: or | and |和|或|、)(?:" + ChatClaims.CERT_NAMES + ")){0,6}");

    static void assertions(String folded, ReplyBasis basis, Set<Violation> out) {
        for (Sentence s : ReplyText.sentences(folded)) {
            if (basis.verbatim(s.text())) {
                continue;
            }
            boolean pendingCert = false;
            List<String> clauses = ReplyText.clauses(s.text());
            for (String c : clauses) {
                boolean defers = defers(c, s.question());
                // “CE、RoHS 和 REACH 认证……”切开之后只有名字的几段，跟着后面的走
                if (CERT_NAMES_ONLY.matcher(c).matches()) {
                    pendingCert = true;
                    continue;
                }
                if (pendingCert && !defers && !supported(c, basis)) {
                    out.add(Violation.CERTIFICATION);
                }
                pendingCert = false;
                assertion(c, defers, basis, out);
            }
            if (pendingCert && !(s.question() && ASKS.matcher(s.text()).find())) {
                out.add(Violation.CERTIFICATION);
            }
        }
    }

    private static boolean supported(String clause, ReplyBasis basis) {
        List<Found> found = ChatClaims.find(clause);
        return found.stream().anyMatch(f -> f.claim().kind() == Kind.CERTIFICATION)
                && found.stream().allMatch(f -> basis.supports(f, clause));
    }

    private static void assertion(String clause, boolean defers, ReplyBasis basis, Set<Violation> out) {
        StringBuilder rest = new StringBuilder(clause);
        Set<Kind> matched = EnumSet.noneOf(Kind.class);
        for (Found f : ChatClaims.find(clause)) {
            Kind kind = f.claim().kind();
            if (basis.supports(f, clause)) {
                matched.add(kind);
                for (int i = f.start(); i < f.end(); i++) {
                    rest.setCharAt(i, ' ');
                }
                continue;
            }
            switch (kind) {
                // 数字没有依据，放在“需确认”的话里也不行
                case MONEY -> out.add(Violation.MONEY);
                case TIME -> out.add(Violation.TIME);
                case MOQ -> out.add(Violation.NUMBER);
                case CERTIFICATION -> {
                    if (!defers) {
                        out.add(Violation.CERTIFICATION);
                    }
                    // 名字里的数字（EN71、ISO 9001）不另算
                    for (int i = f.start(); i < f.end(); i++) {
                        rest.setCharAt(i, ' ');
                    }
                }
            }
        }
        String left = rest.toString();
        if (VAGUE_MONEY.matcher(left).find()) {
            out.add(Violation.MONEY);
        }
        if (DISCOUNT.matcher(left).find()) {
            out.add(Violation.DISCOUNT);
        }
        if (!defers) {
            if (FREE.matcher(left).find()) {
                out.add(Violation.MONEY);
            }
            if (DATE.matcher(left).find()) {
                out.add(Violation.TIME);
            }
            if (STOCK.matcher(left).find()) {
                out.add(Violation.STOCK);
            }
            if (!matched.contains(Kind.CERTIFICATION) && CERT.matcher(left).find()) {
                out.add(Violation.CERTIFICATION);
            }
            if (!matched.contains(Kind.MOQ) && MOQ.matcher(left).find()) {
                out.add(Violation.NUMBER);
            }
            moq(clause, basis, out);
        }
        if (ReplyNumbers.unaccounted(left)) {
            out.add(Violation.NUMBER);
        }
    }

    private static void moq(String clause, ReplyBasis basis, Set<Violation> out) {
        Matcher m = MOQ_IS.matcher(clause);
        while (m.find()) {
            if (!basis.moqIs(quantity(m))) {
                out.add(Violation.NUMBER);
            }
        }
        m = MOQ_ENOUGH.matcher(clause);
        while (m.find()) {
            if (!basis.moqAtMost(quantity(m))) {
                out.add(Violation.NUMBER);
            }
        }
    }

    /** 匹配到的那个数量；认不出返回 -1。 */
    private static long quantity(Matcher m) {
        for (int i = 1; i <= m.groupCount(); i++) {
            if (m.group(i) != null) {
                return ChatClaims.quantity(m.group(i).strip());
            }
        }
        return -1;
    }
}
