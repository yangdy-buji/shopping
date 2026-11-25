package com.yuanyuan.chat.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/** 聊天入参的归一与校验；不合法抛 COMMON_INVALID_ARGUMENT，details.field 给字段名。 */
final class ChatTexts {

    static final int TEXT_MAX = 4000;
    static final int PAGE_MAX = 300;
    static final int LIST_MAX = 30;

    private static final Pattern CLIENT_ID = Pattern.compile("[A-Za-z0-9_-]{8,64}");
    private static final Pattern SLUG = Pattern.compile("[a-z0-9]+(-[a-z0-9]+)*");
    /** 换行与制表符以外的控制字符。 */
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}&&[^\\n\\t]]");

    private ChatTexts() {}

    static String clientMessageId(String v) {
        if (v == null || !CLIENT_ID.matcher(v).matches()) {
            throw invalid("clientMessageId");
        }
        return v;
    }

    static String text(String v) {
        if (v == null) {
            throw invalid("text");
        }
        String t = CONTROL.matcher(v.replace("\r\n", "\n").replace('\r', '\n'))
                .replaceAll("")
                .strip();
        if (t.isEmpty() || t.length() > TEXT_MAX) {
            throw invalid("text");
        }
        return t;
    }

    /** 坐席确认过的译文：比原文可以长一些。 */
    static String translation(String v) {
        String t = CONTROL.matcher(v.replace("\r\n", "\n").replace('\r', '\n'))
                .replaceAll("")
                .strip();
        if (t.isEmpty() || t.length() > 2 * TEXT_MAX) {
            throw invalid("translation");
        }
        return t;
    }

    static String language(String v) {
        if (!"en".equals(v) && !"zh".equals(v)) {
            throw invalid("language");
        }
        return v;
    }

    /** 只留路径：查询串与片段可能带个人信息。不是站内路径按没有处理。 */
    static String page(String v) {
        if (v == null || !v.startsWith("/") || v.startsWith("//")) {
            return null;
        }
        String p = v.split("[?#]", 2)[0];
        if (p.length() > PAGE_MAX || CONTROL.matcher(p).find() || p.indexOf('\n') >= 0 || p.indexOf('\t') >= 0) {
            return null;
        }
        return p;
    }

    /** 形状不对按没有处理（页面带入的上下文，不值得拒绝整条消息）。 */
    static String slug(String v) {
        return v != null && v.length() <= 96 && SLUG.matcher(v).matches() ? v : null;
    }

    static List<String> slugs(List<String> v) {
        if (v == null) {
            return List.of();
        }
        if (v.size() > LIST_MAX) {
            throw invalid("listSlugs");
        }
        return v.stream()
                .map(ChatTexts::slug)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
    }

    private static BizException invalid(String field) {
        return new BizException(
                CommonError.COMMON_INVALID_ARGUMENT,
                MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "chat.field", field),
                Map.of("field", field));
    }
}
