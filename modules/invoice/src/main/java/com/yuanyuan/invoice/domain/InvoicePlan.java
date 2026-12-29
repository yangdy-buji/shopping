package com.yuanyuan.invoice.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * 开票决策（纯函数，cn-#39）。
 *
 * <ul>
 *   <li>应开：每行净额（实付 − 已退）&gt; 0 的行，加运费余额 &gt; 0 时的运费行；行税额按净额与下单时税率重算（价内税 = 净额 × r ÷ (1 + r)，
 *       四舍五入到分），部分退款后不按比例摊原税额。数量为未退数量，全退数量但仍有净额（折让）时用原数量。
 *   <li>决策：有有效蓝票且金额、抬头版本都一致 → 已开具；不一致 → 先红冲（金额变了为 RETURN，只换抬头为 WRONG_ISSUE）；
 *       没有有效蓝票时，子单完成且应开 &gt; 0 → 开蓝票，子单完成或关闭且应开为 0 → 无需开票，其他 → 等。
 * </ul>
 */
public final class InvoicePlan {

    /** 行名称上限（数电发票项目名称）。 */
    static final int NAME_MAX = 90;

    public static final String FREIGHT_NAME = "运费";
    public static final String TAX_RATE_MISSING = "TAX_RATE_MISSING";
    public static final String TAX_CODE_MISSING = "TAX_CODE_MISSING";
    public static final String FREIGHT_TAX_CODE_MISSING = "FREIGHT_TAX_CODE_MISSING";

    private InvoicePlan() {}

    /**
     * 取数行。
     *
     * @param net 净额（含税）
     * @param remainingQuantity 未退数量
     */
    public record SourceLine(
            String title,
            String taxCode,
            BigDecimal quantity,
            BigDecimal remainingQuantity,
            BigDecimal net,
            BigDecimal taxRate) {}

    /** 发票行（金额含税）。 */
    public record Line(
            String name,
            String taxCode,
            BigDecimal quantity,
            BigDecimal amount,
            BigDecimal taxRate,
            BigDecimal taxAmount) {}

    /**
     * 应开。
     *
     * @param problem 不能开具的原因（税率、税码缺失）；为空表示可开
     */
    public record Target(List<Line> lines, BigDecimal total, BigDecimal totalTax, String problem) {

        public Target {
            lines = List.copyOf(lines);
        }

        public boolean empty() {
            return total.signum() == 0;
        }
    }

    public static Target target(
            List<SourceLine> source, BigDecimal freightNet, BigDecimal freightTaxRate, String freightTaxCode) {
        List<Line> lines = new ArrayList<>();
        String problem = null;
        BigDecimal total = BigDecimal.ZERO;
        BigDecimal totalTax = BigDecimal.ZERO;
        for (SourceLine s : source) {
            if (s.net() == null || s.net().signum() <= 0) {
                continue;
            }
            if (s.taxRate() == null) {
                problem = problem == null ? TAX_RATE_MISSING : problem;
                continue;
            }
            if (s.taxCode() == null || s.taxCode().isBlank()) {
                problem = problem == null ? TAX_CODE_MISSING : problem;
                continue;
            }
            BigDecimal qty = quantity(s);
            Line l = new Line(
                    name(s.title()), s.taxCode().strip(), qty, s.net(), s.taxRate(), includedTax(s.net(), s.taxRate()));
            lines.add(l);
            total = total.add(l.amount());
            totalTax = totalTax.add(l.taxAmount());
        }
        if (freightNet != null && freightNet.signum() > 0) {
            if (freightTaxRate == null) {
                problem = problem == null ? TAX_RATE_MISSING : problem;
            } else if (freightTaxCode == null || !freightTaxCode.strip().matches("\\d{19}")) {
                problem = problem == null ? FREIGHT_TAX_CODE_MISSING : problem;
            } else {
                Line l = new Line(
                        FREIGHT_NAME,
                        freightTaxCode.strip(),
                        BigDecimal.ONE,
                        freightNet,
                        freightTaxRate,
                        includedTax(freightNet, freightTaxRate));
                lines.add(l);
                total = total.add(l.amount());
                totalTax = totalTax.add(l.taxAmount());
            }
        }
        return new Target(lines, total, totalTax, problem);
    }

    /** 由入驻商家开票的应开金额：税率税码由商家自己定，这里只给名称、数量与含税金额。 */
    public static Target sellerTarget(List<SourceLine> source, BigDecimal freightNet) {
        List<Line> lines = new ArrayList<>();
        for (SourceLine s : source) {
            if (s.net() != null && s.net().signum() > 0) {
                lines.add(sellerLine(name(s.title()), quantity(s), s.net()));
            }
        }
        if (freightNet != null && freightNet.signum() > 0) {
            lines.add(sellerLine(FREIGHT_NAME, BigDecimal.ONE, freightNet));
        }
        BigDecimal total = lines.stream().map(Line::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new Target(lines, total, BigDecimal.ZERO, null);
    }

    private static Line sellerLine(String name, BigDecimal quantity, BigDecimal amount) {
        return new Line(name, "", quantity, amount, BigDecimal.ZERO, BigDecimal.ZERO);
    }

    private static BigDecimal quantity(SourceLine s) {
        return s.remainingQuantity() != null && s.remainingQuantity().signum() > 0
                ? s.remainingQuantity()
                : s.quantity();
    }

    /** 价内税额，四舍五入到分（与 common-core InclusiveTaxRates.includedTax 同一口径）。 */
    static BigDecimal includedTax(BigDecimal gross, BigDecimal rate) {
        if (gross.signum() <= 0 || rate.signum() == 0) {
            return BigDecimal.ZERO.setScale(2);
        }
        return gross.multiply(rate).divide(BigDecimal.ONE.add(rate), 2, RoundingMode.HALF_UP);
    }

    private static String name(String title) {
        String t = title == null || title.isBlank() ? "商品" : title.strip();
        return t.length() <= NAME_MAX ? t : t.substring(0, NAME_MAX);
    }

    /** 有效蓝票的摘要。 */
    public record ActiveBlue(BigDecimal amount, int titleRev) {}

    public enum Step {
        /** 等子单完成。 */
        WAIT,
        /** 有效蓝票与应开一致。 */
        MATCHED,
        /** 开蓝票。 */
        ISSUE,
        /** 先红冲有效蓝票。 */
        RED,
        /** 无需开票。 */
        CANCEL,
        /** 应开但取数有问题（税率、税码缺失）。 */
        FAIL
    }

    /** @param reason RED 时为 RETURN / WRONG_ISSUE；FAIL 时为问题码 */
    public record Decision(Step step, String reason) {}

    /**
     * @param completed 子单已完成
     * @param closed 子单已关闭
     */
    public static Decision decide(boolean completed, boolean closed, ActiveBlue blue, int titleRev, Target target) {
        if (blue != null) {
            boolean sameAmount = target.problem() == null && blue.amount().compareTo(target.total()) == 0;
            if (sameAmount && blue.titleRev() == titleRev) {
                return new Decision(Step.MATCHED, null);
            }
            if (target.problem() != null) {
                // 取数有问题时不动已开的蓝票：先修配置，再重试
                return new Decision(Step.FAIL, target.problem());
            }
            return new Decision(Step.RED, sameAmount ? "WRONG_ISSUE" : "RETURN");
        }
        if ((completed || closed) && target.empty() && target.problem() == null) {
            return new Decision(Step.CANCEL, null);
        }
        if (!completed) {
            return new Decision(Step.WAIT, null);
        }
        if (target.problem() != null) {
            return new Decision(Step.FAIL, target.problem());
        }
        return new Decision(Step.ISSUE, null);
    }
}
