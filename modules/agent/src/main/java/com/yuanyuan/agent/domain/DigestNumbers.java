package com.yuanyuan.agent.domain;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 经营日报的数字格式与「双重校验」（平台 SPI 计划 N3 步骤 4；AI 自动化页「护栏 → 双重校验」「财务与运维 → 经营日报：数字来自报表接口，AI 只写解读」）。
 *
 * <p>数字由代码格式化（邮件与交给 AI 的变量是同一个字符串）；AI 的解读里出现的每个数字都必须能在输入里找到（去掉 $、千分位逗号与 %，
 * 按数值比较，12.50 与 12.5 相同），否则整段解读作废。
 */
public final class DigestNumbers {

    public static final String NOT_AVAILABLE = "n/a";

    private static final Pattern NUMBER = Pattern.compile("\\d[\\d,]*(?:\\.\\d+)?");

    private DigestNumbers() {}

    /** $1,234.56（负数 -$1.00）；空为 $0.00。 */
    public static String money(Money m) {
        BigDecimal v = m == null ? BigDecimal.ZERO : m.amount();
        DecimalFormat f = new DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(Locale.US));
        String s = f.format(v.abs().setScale(2, RoundingMode.HALF_UP));
        return (v.signum() < 0 ? "-$" : "$") + s;
    }

    /** 比例（0–1）→ 百分数两位小数，如 0.1250 → 12.50%；空为 n/a。 */
    public static String percent(BigDecimal fraction) {
        if (fraction == null) {
            return NOT_AVAILABLE;
        }
        return fraction.multiply(BigDecimal.valueOf(100))
                        .setScale(2, RoundingMode.HALF_UP)
                        .toPlainString() + "%";
    }

    public static String count(long n) {
        DecimalFormat f = new DecimalFormat("#,##0", DecimalFormatSymbols.getInstance(Locale.US));
        return f.format(n);
    }

    public static String decimal(BigDecimal d) {
        return d == null ? "0" : d.stripTrailingZeros().toPlainString();
    }

    /** 文本里的全部数字（规范化后：去逗号、去尾零）。 */
    public static Set<String> numbersIn(String text) {
        Set<String> out = new HashSet<>();
        if (text == null) {
            return out;
        }
        Matcher m = NUMBER.matcher(text);
        while (m.find()) {
            out.add(normalize(m.group()));
        }
        return out;
    }

    /**
     * 解读是否只用了输入里的数字。
     *
     * @param texts 解读的各句
     * @param inputs 交给 AI 的变量值（已格式化的字符串）
     * @param alsoAllowed 另外允许的数字（如提示里写明的「近 7 日」的 7、业务日的年月日）
     */
    public static boolean grounded(List<String> texts, Collection<String> inputs, Collection<String> alsoAllowed) {
        Set<String> allowed = new HashSet<>();
        inputs.forEach(v -> allowed.addAll(numbersIn(v)));
        alsoAllowed.forEach(v -> allowed.addAll(numbersIn(v)));
        for (String t : texts) {
            for (String n : numbersIn(t)) {
                if (!allowed.contains(n)) {
                    return false;
                }
            }
        }
        return true;
    }

    static String normalize(String raw) {
        String s = raw.replace(",", "");
        try {
            BigDecimal d = new BigDecimal(s).stripTrailingZeros();
            return d.scale() < 0 ? d.setScale(0).toPlainString() : d.toPlainString();
        } catch (NumberFormatException e) {
            return s;
        }
    }
}
