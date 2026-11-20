package com.yuanyuan.selection.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 六维打分（纯函数；选品页「综合分模型」，平台 SPI 计划 X2 步骤 6；设计变更 platform-spi #622；X4 供应维补供应商历史，公式 v2，#660）。每维 0–100（两位小数），综合分 = Σ 权重 × 维度分 × 置信系数。
 * AI 不参与打分：竞争与价格位置在 AI 报告前一律中性 50，报告给出带来源（已核实）的竞品价格后只重算这一维。依据不写自然语言，存资源 key 与数字参数（后台按语言渲染）。
 */
public final class ScoreModel {

    /** 「无数据」的中性分。 */
    public static final BigDecimal NEUTRAL = new BigDecimal("50.00");

    private ScoreModel() {}

    /**
     * 一维的分数与依据。
     *
     * @param basisKey 依据的资源 key（{@code SELECTION_BASIS.<维度>}）
     * @param basisArgs 依据的参数（按资源 key 的 {0}、{1}… 顺序；数字、计数、布尔，不含个人信息）
     */
    public record Dimension(String code, BigDecimal score, String basisKey, List<String> basisArgs) {
        public Dimension {
            basisArgs = List.copyOf(basisArgs);
        }
    }

    public record Score(BigDecimal total, BigDecimal weighted, BigDecimal confidence, List<Dimension> dimensions) {
        public Optional<Dimension> dimension(String code) {
            return dimensions.stream().filter(d -> d.code().equals(code)).findFirst();
        }
    }

    /**
     * 打分输入（都由代码算出）。
     *
     * @param demandStrength 主题当天信号强度的加权均值（0–1，权重为来源权重）
     * @param signalCount 当天信号条数
     * @param recentDaily 近 7 天（含当天）每天强度之和的日均
     * @param baseDaily 之前 21 天（第 8–28 天）每天强度之和的日均
     * @param activeDays7 近 7 天有信号的天数
     * @param marginRate 建议价下毛利率
     * @param marginAmount 建议价下毛利额（美元）
     * @param marginFloor 毛利率底线
     * @param stock 美国仓库存
     * @param fastestMaxDays 最快可达方式的最慢天数
     * @param maxDeliveryDays 平台承诺时效
     * @param competitorPrices 已核实来源的竞品价格（美元；报告前为空）
     * @param suggestedPrice 建议价（美元）
     * @param categoryKnown 主题映射到了平台类目
     * @param inFocus 类目在一期重点品类内（重点品类为空时视为在内）
     * @param categoryFlags 类目合规标记
     * @param brandUnchecked AI 品牌初筛没做成
     * @param supplier 供应商历史履约记录（公式 v2；样本不足或没有时为空，供应维按 v1 计算）
     */
    public record Inputs(
            BigDecimal demandStrength,
            int signalCount,
            int sourceCount,
            BigDecimal recentDaily,
            BigDecimal baseDaily,
            int activeDays7,
            BigDecimal marginRate,
            BigDecimal marginAmount,
            BigDecimal marginFloor,
            long stock,
            int fastestMaxDays,
            int maxDeliveryDays,
            List<BigDecimal> competitorPrices,
            BigDecimal suggestedPrice,
            boolean categoryKnown,
            boolean inFocus,
            Set<String> categoryFlags,
            boolean brandUnchecked,
            SupplierRecord supplier) {
        public Inputs {
            competitorPrices = List.copyOf(competitorPrices);
            categoryFlags = Set.copyOf(categoryFlags);
        }

        /** 公式 v1 的形状（没有供应商历史）。 */
        public Inputs(
                BigDecimal demandStrength,
                int signalCount,
                int sourceCount,
                BigDecimal recentDaily,
                BigDecimal baseDaily,
                int activeDays7,
                BigDecimal marginRate,
                BigDecimal marginAmount,
                BigDecimal marginFloor,
                long stock,
                int fastestMaxDays,
                int maxDeliveryDays,
                List<BigDecimal> competitorPrices,
                BigDecimal suggestedPrice,
                boolean categoryKnown,
                boolean inFocus,
                Set<String> categoryFlags,
                boolean brandUnchecked) {
            this(
                    demandStrength,
                    signalCount,
                    sourceCount,
                    recentDaily,
                    baseDaily,
                    activeDays7,
                    marginRate,
                    marginAmount,
                    marginFloor,
                    stock,
                    fastestMaxDays,
                    maxDeliveryDays,
                    competitorPrices,
                    suggestedPrice,
                    categoryKnown,
                    inFocus,
                    categoryFlags,
                    brandUnchecked,
                    null);
        }

        /** 带上供应商历史。 */
        public Inputs withSupplier(SupplierRecord record) {
            return new Inputs(
                    demandStrength,
                    signalCount,
                    sourceCount,
                    recentDaily,
                    baseDaily,
                    activeDays7,
                    marginRate,
                    marginAmount,
                    marginFloor,
                    stock,
                    fastestMaxDays,
                    maxDeliveryDays,
                    competitorPrices,
                    suggestedPrice,
                    categoryKnown,
                    inFocus,
                    categoryFlags,
                    brandUnchecked,
                    record);
        }

        /** 只换竞品价格（报告后重算竞争维）。 */
        public Inputs withCompetitorPrices(List<BigDecimal> prices) {
            return new Inputs(
                    demandStrength,
                    signalCount,
                    sourceCount,
                    recentDaily,
                    baseDaily,
                    activeDays7,
                    marginRate,
                    marginAmount,
                    marginFloor,
                    stock,
                    fastestMaxDays,
                    maxDeliveryDays,
                    prices,
                    suggestedPrice,
                    categoryKnown,
                    inFocus,
                    categoryFlags,
                    brandUnchecked,
                    supplier);
        }
    }

    /**
     * 供应商历史履约（公式 v2，设计变更 platform-spi #660）：近 {@code selection.supplier-history.days} 天已提交的采购单里被以缺货拒单的比例、
     * 索赔（供应商责任的售后）比例。只有采购单数达到 {@code selection.supplier-history.min-orders} 才给出，否则为空。
     *
     * @param orders 采购单数
     * @param stockoutRate 缺货率（0–1）
     * @param disputeRate 纠纷率（0–1）
     */
    public record SupplierRecord(long orders, BigDecimal stockoutRate, BigDecimal disputeRate) {}

    /** 缺货率达到这个值时「历史可靠性」的缺货一半记 0 分。 */
    static final BigDecimal STOCKOUT_RATE_CAP = new BigDecimal("0.20");

    /** 纠纷率达到这个值时「历史可靠性」的纠纷一半记 0 分。 */
    static final BigDecimal DISPUTE_RATE_CAP = new BigDecimal("0.10");

    public static Score score(Inputs in, ScoreWeights w) {
        List<Dimension> dims = new ArrayList<>();
        dims.add(demand(in));
        dims.add(growth(in));
        dims.add(profit(in));
        dims.add(supply(in));
        dims.add(competition(in.competitorPrices(), in.suggestedPrice()));
        dims.add(fit(in));
        return combine(dims, in.sourceCount(), w);
    }

    /** 六维分数 → 综合分（加权和两位小数，再乘置信系数）。报告后只重算竞争维时也用它。 */
    public static Score combine(List<Dimension> dims, int sourceCount, ScoreWeights w) {
        BigDecimal weighted = BigDecimal.ZERO;
        for (Dimension d : dims) {
            weighted = weighted.add(w.weight(d.code()).multiply(d.score()));
        }
        weighted = weighted.setScale(2, RoundingMode.HALF_UP);
        BigDecimal conf = Confidence.factor(sourceCount);
        BigDecimal total = weighted.multiply(conf).setScale(2, RoundingMode.HALF_UP);
        return new Score(total, weighted, conf, List.copyOf(dims));
    }

    /** 需求热度 = 100 × 当天信号强度的加权均值。 */
    static Dimension demand(Inputs in) {
        return new Dimension(
                ScoreWeights.DEMAND,
                pct(in.demandStrength().doubleValue()),
                "SELECTION_BASIS.demand",
                args("signals", in.signalCount(), "sources", in.sourceCount(), "strength", in.demandStrength()));
    }

    /**
     * 增长与持续性：r = (近 7 天日均 + 0.05) ÷ (之前 21 天日均 + 0.05)，基础分 = 50 + 50 × (r² − 1) ÷ (r² + 1)（即 50 + 50·tanh(ln r)，持平 50）；
     * 近 7 天只有 1 天有信号（一两天爆发）× 0.6，2 天 × 0.85，3 天及以上不扣。季节性一期不计（选品页「待确认」）。
     */
    static Dimension growth(Inputs in) {
        double r = (in.recentDaily().doubleValue() + 0.05) / (in.baseDaily().doubleValue() + 0.05);
        double r2 = r * r;
        double base = 50 + 50 * (r2 - 1) / (r2 + 1);
        double persistence = in.activeDays7() >= 3 ? 1.0 : in.activeDays7() == 2 ? 0.85 : 0.6;
        return new Dimension(
                ScoreWeights.GROWTH,
                clamp(base * persistence),
                "SELECTION_BASIS.growth",
                args("ratio", round2(r), "activeDays", in.activeDays7()));
    }

    /** 利润空间 = 100 × (0.6 × 毛利率超出底线的程度（超出 30 个百分点满分）+ 0.4 × 毛利额（15 美元满分））。 */
    static Dimension profit(Inputs in) {
        double rate = clamp01((in.marginRate().doubleValue() - in.marginFloor().doubleValue()) / 0.30);
        double amount = clamp01(in.marginAmount().doubleValue() / 15.0);
        return new Dimension(
                ScoreWeights.PROFIT,
                pct(0.6 * rate + 0.4 * amount),
                "SELECTION_BASIS.profit",
                args("marginRate", in.marginRate(), "marginAmount", in.marginAmount()));
    }

    /**
     * 供应可靠性（公式 v2）。没有供应商历史时 = 100 × (0.5 × 库存深度 + 0.5 × 时效)（与 v1 相同）：库存深度 = log10(库存) ÷ 3（1000 件满分）；
     * 时效 3 天内满分、到承诺时效 0.4、线性。有供应商历史时 = 100 × (0.35 × 库存深度 + 0.35 × 时效 + 0.30 × 历史可靠性)，历史可靠性 =
     * 1 − 0.5 × min(1, 缺货率 ÷ 0.20) − 0.5 × min(1, 纠纷率 ÷ 0.10)（选品页「该供应商历史缺货率与纠纷率（上线后积累）」，平台 SPI X4）。
     */
    static Dimension supply(Inputs in) {
        double stock = in.stock() <= 1 ? 0 : clamp01(StrictMath.log10(in.stock()) / 3.0);
        double delivery;
        int max = Math.max(4, in.maxDeliveryDays());
        if (in.fastestMaxDays() <= 3) {
            delivery = 1.0;
        } else if (in.fastestMaxDays() >= max) {
            delivery = in.fastestMaxDays() == max ? 0.4 : 0.0;
        } else {
            delivery = 1.0 - 0.6 * (in.fastestMaxDays() - 3) / (double) (max - 3);
        }
        SupplierRecord h = in.supplier();
        if (h == null || h.stockoutRate() == null || h.disputeRate() == null) {
            return new Dimension(
                    ScoreWeights.SUPPLY,
                    pct(0.5 * stock + 0.5 * delivery),
                    "SELECTION_BASIS.supply",
                    args("stock", in.stock(), "days", in.fastestMaxDays()));
        }
        double reliability = 1
                - 0.5 * clamp01(h.stockoutRate().doubleValue() / STOCKOUT_RATE_CAP.doubleValue())
                - 0.5 * clamp01(h.disputeRate().doubleValue() / DISPUTE_RATE_CAP.doubleValue());
        return new Dimension(
                ScoreWeights.SUPPLY,
                pct(0.35 * stock + 0.35 * delivery + 0.30 * reliability),
                "SELECTION_BASIS.supply.history",
                args(
                        "stock",
                        in.stock(),
                        "days",
                        in.fastestMaxDays(),
                        "orders",
                        h.orders(),
                        "stockoutPct",
                        percent(h.stockoutRate()),
                        "disputePct",
                        percent(h.disputeRate())));
    }

    private static BigDecimal percent(BigDecimal rate) {
        return rate.multiply(BigDecimal.valueOf(100)).setScale(1, RoundingMode.HALF_UP);
    }

    /**
     * 竞争与价格位置：没有已核实的竞品价格时中性 50；有时取区间 [最低, 最高]：建议价 ≤ 最低 90 分，区间内从 90 线性降到 40，高于最高 20 分，
     * 高出 10% 以上 10 分。
     */
    public static Dimension competition(List<BigDecimal> competitorPrices, BigDecimal suggestedPrice) {
        if (competitorPrices.isEmpty()) {
            return new Dimension(ScoreWeights.COMPETITION, NEUTRAL, "SELECTION_BASIS.competition.none", List.of());
        }
        double lo = competitorPrices.stream()
                .mapToDouble(BigDecimal::doubleValue)
                .min()
                .orElse(0);
        double hi = competitorPrices.stream()
                .mapToDouble(BigDecimal::doubleValue)
                .max()
                .orElse(0);
        double p = suggestedPrice.doubleValue();
        double s;
        if (p <= lo) {
            s = 90;
        } else if (p <= hi) {
            s = hi == lo ? 90 : 90 - 50 * (p - lo) / (hi - lo);
        } else {
            s = p > hi * 1.1 ? 10 : 20;
        }
        return new Dimension(
                ScoreWeights.COMPETITION,
                clamp(s),
                "SELECTION_BASIS.competition",
                args("prices", competitorPrices.size(), "low", round2(lo), "high", round2(hi)));
    }

    /**
     * 契合度与风险：从 80 起扣：不在一期重点品类 −20、类目未映射 −10、带电或危险品（BATTERIES / HAZMAT）−15、Prop 65 −10、AI 品牌初筛没做成 −20。
     */
    static Dimension fit(Inputs in) {
        double s = 80;
        if (!in.inFocus()) {
            s -= 20;
        }
        if (!in.categoryKnown()) {
            s -= 10;
        }
        if (in.categoryFlags().contains("BATTERIES") || in.categoryFlags().contains("HAZMAT")) {
            s -= 15;
        }
        if (in.categoryFlags().contains("PROP65")) {
            s -= 10;
        }
        if (in.brandUnchecked()) {
            s -= 20;
        }
        return new Dimension(
                ScoreWeights.FIT,
                clamp(s),
                "SELECTION_BASIS.fit",
                args(
                        "inFocus",
                        in.inFocus(),
                        "categoryKnown",
                        in.categoryKnown(),
                        "brandUnchecked",
                        in.brandUnchecked()));
    }

    /** 参数按「名字, 值」成对写（名字只为可读），只保留值的顺序。 */
    private static List<String> args(Object... kv) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            Object v = kv[i + 1];
            out.add(v instanceof BigDecimal b ? b.stripTrailingZeros().toPlainString() : String.valueOf(v));
        }
        return out;
    }

    private static BigDecimal pct(double unit) {
        return clamp(unit * 100);
    }

    private static BigDecimal clamp(double v) {
        double c = Math.max(0, Math.min(100, v));
        return BigDecimal.valueOf(c).setScale(2, RoundingMode.HALF_UP);
    }

    private static double clamp01(double v) {
        return Math.max(0, Math.min(1, v));
    }

    private static BigDecimal round2(double v) {
        return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP);
    }
}
