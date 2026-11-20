package com.yuanyuan.growth.domain;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 文案里的美元金额（引流页生成流程第 4 步「价格与当前售价一致」）：{@code $19.99}、{@code $ 19}、{@code $1,299.00}、{@code US$19.99}。
 * 每个金额都必须等于引用商品某个在售 offer 的当前售价或划线价（帖子写「原价 $X，现价 $Y」是常见写法），否则视为不一致。
 */
public final class PriceMentions {

    private static final Pattern AMOUNT =
            Pattern.compile("\\$\\s?((?:\\d{1,3}(?:,\\d{3})+|\\d+)(?:\\.\\d{1,2})?)(?![\\d.,]*\\d)");

    public record Mention(BigDecimal amount, String matched, int start, int end) {}

    private PriceMentions() {}

    public static List<Mention> find(String text) {
        List<Mention> out = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return out;
        }
        Matcher m = AMOUNT.matcher(text);
        while (m.find()) {
            BigDecimal v = new BigDecimal(m.group(1).replace(",", ""));
            out.add(new Mention(v, m.group(), m.start(), m.end()));
        }
        return out;
    }

    /** 金额是否等于其中之一（按数值比较，19.9 等于 19.90）。 */
    public static boolean matchesAny(BigDecimal amount, Collection<BigDecimal> allowed) {
        return allowed.stream().anyMatch(a -> a != null && a.compareTo(amount) == 0);
    }
}
