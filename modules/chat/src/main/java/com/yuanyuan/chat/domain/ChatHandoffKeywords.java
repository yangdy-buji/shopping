package com.yuanyuan.chat.domain;

import com.yuanyuan.chat.api.ChatHandoffReason;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/** 买家文字里直接看得出要转人工的：要求真人、合同 / 付款 / 索赔、投诉与法律（设计 22-B2B 贸易站 §6.2）。模型没认出来也算。 */
public final class ChatHandoffKeywords {

    private static final Pattern PERSON = Pattern.compile(
            "\\b(?:talk|speak|chat|connect|transfer|switch)\\w*\\s+(?:me\\s+|us\\s+)?(?:to|with)\\b[^.!?]{0,16}"
                    + "\\b(?:human|person|agent|representative|rep|sales|someone|colleague|manager)\\b(?!-)|\\b(?:real|live) (?:person|human|agent)\\b"
                    + "|\\bhuman (?:agent|support|help|please)\\b|转人工|人工客服|人工服务|找人工|要人工|真人|找个人");

    private static final Pattern COMMERCIAL = Pattern.compile(
            "\\b(?:contract|refunds?|chargebacks?|compensation|proforma|invoice|purchase order|down ?payment|deposit)\\b|合同|索赔|赔偿|退款|定金|订金|形式发票|付款方式");

    private static final Pattern COMPLAINT = Pattern.compile(
            "\\b(?:lawyers?|attorney|lawsuit|sue you|legal action|scam|scammers?|fraud|complaint|file a complaint)\\b|律师|起诉|投诉|诈骗|骗子|举报");

    /** 表示上一个回答没解决。 */
    private static final Pattern UNRESOLVED = Pattern.compile(
            "\\b(?:not (?:helpful|what i (?:asked|meant|want))|didn'?t (?:help|answer)|doesn'?t (?:help|answer)|does not (?:help|answer)"
                    + "|useless|you (?:already|just) said that|still (?:don'?t|do not|not)|that'?s not (?:it|what|helpful|an answer)|wrong answer)\\b"
                    + "|没解决|没有解决|没用|没帮助|答非所问|不是我(?:问|要|想)|还是不(?:懂|明白|清楚|知道)|你没回答|没回答");

    private ChatHandoffKeywords() {}

    public static Optional<ChatHandoffReason> reason(String text) {
        String t = text.toLowerCase(Locale.ROOT).replace('’', '\'');
        if (PERSON.matcher(t).find()) {
            return Optional.of(ChatHandoffReason.BUYER_REQUEST);
        }
        if (COMPLAINT.matcher(t).find()) {
            return Optional.of(ChatHandoffReason.KEYWORD);
        }
        return COMMERCIAL.matcher(t).find() ? Optional.of(ChatHandoffReason.COMMERCIAL_TERMS) : Optional.empty();
    }

    public static boolean unresolved(String text) {
        return UNRESOLVED
                .matcher(text.toLowerCase(Locale.ROOT).replace('’', '\''))
                .find();
    }
}
