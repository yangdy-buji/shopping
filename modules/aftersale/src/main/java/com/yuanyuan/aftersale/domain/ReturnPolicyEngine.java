package com.yuanyuan.aftersale.domain;

import com.yuanyuan.aftersale.api.AftersaleError;
import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.aftersale.api.Responsibility;
import com.yuanyuan.aftersale.api.ReturnMethod;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.Month;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 政策判定（设计“一期退货与退款政策 · 政策判定（ReturnPolicyEngine）”、未收到货、退款时机）。纯函数：
 * 硬性条件不满足抛 BizException（申请不成立），软性条件决定“政策内”（自动批准）还是转客服审核。
 */
public final class ReturnPolicyEngine {

    /** 业务日时区（总纲 §11）。 */
    public static final ZoneId BUSINESS_ZONE = SiteContext.businessZone();

    private static final Set<String> AUTO_RESHIP_REASONS = Set.of("MISSING_ITEM", "WRONG_ITEM", "DAMAGED_IN_SHIPPING");
    /** 补发须寄回原件的原因（错发、破损寄回核实）。 */
    private static final Set<String> RESHIP_WITH_RETURN_REASONS = Set.of("WRONG_ITEM");

    private ReturnPolicyEngine() {}

    /**
     * 下单时的售后政策快照（交易 order_item.after_sale_policy）。
     *
     * @param returnDays 无理由退货天数；为 0 且有政策版本表示不可无理由退货，无政策版本表示按平台默认
     * @param refundOnly 只能仅退款（不开放退货退款）
     * @param freeReturn 卖家承担退货运费（买家责任原因也不扣面单费）
     * @param qualityHours 生鲜口径（cn-#145）：非空时质量问题按这么多小时截止，只能仅退款，不补发、不支持无理由退货
     */
    public record PolicySnapshot(
            int returnDays, boolean refundOnly, boolean freeReturn, String policyVersion, Integer qualityHours) {
        public static final PolicySnapshot DEFAULT = new PolicySnapshot(0, false, false, null);

        public PolicySnapshot(int returnDays, boolean refundOnly, boolean freeReturn, String policyVersion) {
            this(returnDays, refundOnly, freeReturn, policyVersion, null);
        }

        public PolicySnapshot {
            refundOnly = refundOnly || qualityHours != null;
        }

        public boolean fresh() {
            return qualityHours != null;
        }

        public boolean nonReturnable() {
            return fresh() || (returnDays <= 0 && policyVersion != null);
        }
    }

    /** 原因配置（aftersale_reason）。 */
    public record ReasonDef(
            String code,
            String name,
            Responsibility responsibility,
            boolean requireEvidence,
            Set<AftersaleType> types,
            Set<String> itemTypes,
            boolean buyerSelectable) {}

    /**
     * 可配置阈值（sys_config aftersale.*）。
     *
     * @param returnlessThreshold 免退货阈值（默认 $10）
     * @param fastRefundMax 首扫即退金额上限（默认 $100）
     * @param inrAutoMax INR 低风险小额自动处理上限
     * @param labelFeeEstimate 退货面单费估算（判定免退货与申请页展示）
     * @param minReturnDays 无理由退货天数下限（sys_config aftersale.return-window-min-days；缺省 0 = 不设下限；中国站 site-init 写 7，
     *     《网络购买商品七日无理由退货暂行办法》，cn-#64）：商品报价快照的天数少于它时按它算
     */
    public record PolicyConfig(
            int defaultReturnDays,
            int qualityDays,
            boolean holidayExtension,
            Money returnlessThreshold,
            Money fastRefundMax,
            Duration inrWait,
            Money inrAutoMax,
            int inrMaxCount90d,
            Money labelFeeEstimate,
            int minReturnDays) {

        /** 不设天数下限（cn-#64 之前的构造器，保留）。 */
        public PolicyConfig(
                int defaultReturnDays,
                int qualityDays,
                boolean holidayExtension,
                Money returnlessThreshold,
                Money fastRefundMax,
                Duration inrWait,
                Money inrAutoMax,
                int inrMaxCount90d,
                Money labelFeeEstimate) {
            this(
                    defaultReturnDays,
                    qualityDays,
                    holidayExtension,
                    returnlessThreshold,
                    fastRefundMax,
                    inrWait,
                    inrAutoMax,
                    inrMaxCount90d,
                    labelFeeEstimate,
                    0);
        }

        public PolicyConfig withMinReturnDays(int days) {
            return new PolicyConfig(
                    defaultReturnDays,
                    qualityDays,
                    holidayExtension,
                    returnlessThreshold,
                    fastRefundMax,
                    inrWait,
                    inrAutoMax,
                    inrMaxCount90d,
                    labelFeeEstimate,
                    Math.max(0, days));
        }

        public static PolicyConfig defaults() {
            return new PolicyConfig(
                    30,
                    90,
                    true,
                    Money.of("10.00", SiteContext.currency()),
                    Money.of("100.00", SiteContext.currency()),
                    Duration.ofHours(48),
                    Money.of("100.00", SiteContext.currency()),
                    2,
                    Money.of("7.99", SiteContext.currency()));
        }
    }

    /** 行的时间事实：signedAt 来自 PackageDelivered；无签收时从自动完成时间起算。 */
    public record LineTiming(Instant paidAt, Instant shippedAt, Instant signedAt, Instant completedAt) {
        public boolean shipped() {
            return shippedAt != null;
        }

        Instant windowStart() {
            return signedAt != null ? signedAt : completedAt;
        }
    }

    /** 退款风险（用户模块 RiskApi.refundRisk）。 */
    public record BuyerRisk(String level, boolean abuseListed, int inrCount90d) {
        public static final BuyerRisk LOW = new BuyerRisk("LOW", false, 0);

        public boolean low() {
            return "LOW".equals(level) && !abuseListed;
        }
    }

    /**
     * @param byBuyer 买家（含买家经客服代客以外的入口）发起：原因须为买家可选、须凭证的原因必须有凭证
     * @param amount 本次申请金额合计（按行）
     * @param quantity 本次申请件数合计（0 = 协商补偿）
     */
    public record Request(
            AftersaleType type,
            ReasonDef reason,
            int evidenceCount,
            PolicySnapshot policy,
            LineTiming timing,
            BuyerRisk risk,
            Money amount,
            Quantity quantity,
            boolean byBuyer,
            ReturnMethod requestedMethod,
            Instant now) {}

    /**
     * @param ruleHits 命中的规则（写入 aftersale_log）
     * @param returnMethod 仅退货退款 / 须寄回的补发
     * @param chargeLabel 面单费从退款扣除（买家责任 + 平台面单 + 非卖家包邮退）
     * @param reshipWithReturn 补发须寄回原件
     */
    public record Decision(
            boolean policyIn,
            List<String> ruleHits,
            ReturnMethod returnMethod,
            boolean chargeLabel,
            boolean reshipWithReturn,
            Instant deadline) {}

    /** 无理由退货截止：起算点 + 天数（站点业务日末）；11–12 月下单延到次年 1 月 31 日；未起算（无签收也未完成）为空。 */
    public static Instant returnDeadline(PolicySnapshot p, LineTiming t, PolicyConfig cfg) {
        Instant start = t.windowStart();
        if (start == null) {
            return null;
        }
        int days = Math.max(p.returnDays() > 0 ? p.returnDays() : cfg.defaultReturnDays(), cfg.minReturnDays());
        Instant deadline =
                endOfBusinessDay(start.atZone(BUSINESS_ZONE).toLocalDate().plusDays(days));
        if (cfg.holidayExtension() && t.paidAt() != null) {
            LocalDate paid = t.paidAt().atZone(BUSINESS_ZONE).toLocalDate();
            if (paid.getMonth() == Month.NOVEMBER || paid.getMonth() == Month.DECEMBER) {
                Instant ext = endOfBusinessDay(LocalDate.of(paid.getYear() + 1, Month.JANUARY, 31));
                if (ext.isAfter(deadline)) {
                    deadline = ext;
                }
            }
        }
        return deadline;
    }

    /** 质量问题截止：生鲜为起算点（签收或自提交货）+ 时限小时数，到点即止；其他为起算点 + 90 天（业务日末）；未起算为空。 */
    public static Instant qualityDeadline(PolicySnapshot p, LineTiming t, PolicyConfig cfg) {
        Instant start = t.windowStart();
        if (start == null) {
            return null;
        }
        if (p.fresh()) {
            return start.plus(Duration.ofHours(p.qualityHours()));
        }
        return endOfBusinessDay(start.atZone(BUSINESS_ZONE).toLocalDate().plusDays(cfg.qualityDays()));
    }

    static Instant endOfBusinessDay(LocalDate d) {
        return ZonedDateTime.of(d, LocalTime.of(23, 59, 59, 999_000_000), BUSINESS_ZONE)
                .toInstant();
    }

    /** 订单行当前可申请的类型（按行判断）：未发出只有未发货仅退款；已发出在质量问题期内开放退货退款（政策允许时）、仅退款与补发。 */
    public static List<AftersaleType> allowedTypes(PolicySnapshot p, LineTiming t, PolicyConfig cfg, Instant now) {
        if (!t.shipped()) {
            return List.of(AftersaleType.REFUND_ONLY_UNSHIPPED);
        }
        Instant q = qualityDeadline(p, t, cfg);
        if (q != null && now.isAfter(q)) {
            return List.of();
        }
        List<AftersaleType> out = new ArrayList<>();
        if (!p.refundOnly()) {
            out.add(AftersaleType.RETURN_REFUND);
        }
        out.add(AftersaleType.REFUND_ONLY_SHIPPED);
        if (!p.fresh()) {
            out.add(AftersaleType.RESHIP);
        }
        return out;
    }

    /** 申请判定：硬性条件不满足抛错；否则给出是否政策内与退货方式。 */
    public static Decision evaluate(Request r, PolicyConfig cfg) {
        ReasonDef reason = r.reason();
        if (reason == null || !reason.types().contains(r.type()) || (r.byBuyer() && !reason.buyerSelectable())) {
            throw new BizException(AftersaleError.AFTERSALE_REASON_INVALID);
        }
        boolean shipped = r.timing().shipped();
        if ((r.type() == AftersaleType.REFUND_ONLY_UNSHIPPED) == shipped) {
            throw new BizException(
                    AftersaleError.AFTERSALE_NOT_ELIGIBLE,
                    // 未发货只能仅退款（未发货）；已发货不能选它（文案按哪一种给出可操作的提示，走查 FC-2，变更 5-#795）
                    MessageText.variant(
                            AftersaleError.AFTERSALE_NOT_ELIGIBLE,
                            shipped ? "typeNeedsShipped" : "typeNeedsUnshipped"));
        }
        if (r.byBuyer() && reason.requireEvidence() && r.evidenceCount() == 0) {
            throw new BizException(AftersaleError.AFTERSALE_EVIDENCE_REQUIRED);
        }
        List<String> hits = new ArrayList<>();
        Instant deadline = null;
        if (shipped) {
            if ((r.type() == AftersaleType.RETURN_REFUND && r.policy().refundOnly())
                    || (r.type() == AftersaleType.RESHIP && r.policy().fresh())) {
                throw new BizException(
                        AftersaleError.AFTERSALE_NOT_ELIGIBLE,
                        MessageText.variant(AftersaleError.AFTERSALE_NOT_ELIGIBLE, "refundOnly"));
            }
            if (reason.responsibility() == Responsibility.BUYER) {
                if (r.policy().nonReturnable()) {
                    throw new BizException(
                            AftersaleError.AFTERSALE_NOT_ELIGIBLE,
                            MessageText.variant(AftersaleError.AFTERSALE_NOT_ELIGIBLE, "nonReturnable"));
                }
                deadline = returnDeadline(r.policy(), r.timing(), cfg);
            } else {
                deadline = qualityDeadline(r.policy(), r.timing(), cfg);
            }
            if (deadline != null && r.now().isAfter(deadline)) {
                throw new BizException(AftersaleError.AFTERSALE_WINDOW_EXPIRED);
            }
            hits.add("IN_WINDOW");
        }
        boolean in;
        if (r.risk().abuseListed() && r.type() != AftersaleType.REFUND_ONLY_UNSHIPPED) {
            in = false;
            hits.add("ABUSE_LISTED");
        } else {
            in = switch (r.type()) {
                case REFUND_ONLY_UNSHIPPED, RETURN_REFUND -> true;
                case RESHIP -> AUTO_RESHIP_REASONS.contains(reason.code());
                case REFUND_ONLY_SHIPPED -> refundOnlyShippedIn(r, cfg, hits);
            };
            if (r.type() == AftersaleType.RETURN_REFUND && r.policy().nonReturnable()) {
                in = false; // 不可退商品的质量问题退货转客服
                hits.add("NON_RETURNABLE");
            }
        }
        hits.add(in ? "POLICY_IN" : "POLICY_OUT");
        ReturnMethod method = null;
        boolean reshipWithReturn = false;
        if (r.type() == AftersaleType.RETURN_REFUND) {
            method = returnMethod(r, cfg, hits);
        } else if (r.type() == AftersaleType.RESHIP && RESHIP_WITH_RETURN_REASONS.contains(reason.code())) {
            reshipWithReturn = true;
            method = ReturnMethod.PREPAID_LABEL;
        }
        boolean charge = chargeLabel(reason.responsibility(), r.policy(), method);
        return new Decision(in, List.copyOf(hits), method, charge, reshipWithReturn, deadline);
    }

    private static boolean refundOnlyShippedIn(Request r, PolicyConfig cfg, List<String> hits) {
        if (r.quantity().isZero()) {
            hits.add("NEGOTIATED_AMOUNT");
            return false;
        }
        return switch (r.reason().code()) {
            case "MISSING_ITEM" -> true;
            case "DEFECTIVE" -> {
                boolean low = !r.amount().greaterThan(cfg.returnlessThreshold());
                hits.add(low ? "LOW_VALUE_RETURNLESS" : "ABOVE_RETURNLESS_THRESHOLD");
                yield low;
            }
            default -> false;
        };
    }

    private static ReturnMethod returnMethod(Request r, PolicyConfig cfg, List<String> hits) {
        boolean cheap = !r.amount().greaterThan(cfg.returnlessThreshold());
        boolean shippingCostly = cfg.labelFeeEstimate().greaterThan(r.amount());
        if (!r.risk().abuseListed() && r.quantity().isPositive() && (cheap || shippingCostly)) {
            hits.add("RETURNLESS");
            return ReturnMethod.RETURNLESS;
        }
        ReturnMethod m = r.requestedMethod();
        if (m == null || m == ReturnMethod.RETURNLESS) {
            return ReturnMethod.PREPAID_LABEL;
        }
        return m;
    }

    /** 面单费从退款扣：买家责任、使用平台面单（预付或二维码）、商品政策不是卖家包邮退。 */
    public static boolean chargeLabel(Responsibility responsibility, PolicySnapshot p, ReturnMethod method) {
        return responsibility == Responsibility.BUYER
                && !p.freeReturn()
                && (method == ReturnMethod.PREPAID_LABEL || method == ReturnMethod.QR_CODE);
    }

    /** 首扫即退：风险低、不在滥用名单、无风控标记且本单退款总额不超过阈值。 */
    public static boolean fastRefund(BuyerRisk risk, Money refundTotal, String riskFlag, PolicyConfig cfg) {
        return risk.low() && riskFlag == null && !refundTotal.greaterThan(cfg.fastRefundMax());
    }

    /**
     * 首扫即退，且没有买家选择“随包裹退回”而还没验收的赠品（cn-#64）：首扫时还不知道赠品有没有寄回，先退就扣不回赠品价值，
     * 这种单等到仓验收后再退（买家选“保留赠品”的，扣款额在退款里已确定，不受影响）。
     */
    public static boolean fastRefund(
            BuyerRisk risk, Money refundTotal, String riskFlag, PolicyConfig cfg, boolean returnGiftPending) {
        return !returnGiftPending && fastRefund(risk, refundTotal, riskFlag, cfg);
    }

    /** INR 开放时刻：已签收为签收后 48 小时；未签收为承诺送达上限（缺失时按发货后 14 天）。 */
    public static Instant inrOpensAt(LineTiming t, Instant promisedDeliveryLatest, PolicyConfig cfg) {
        if (t.signedAt() != null) {
            return t.signedAt().plus(cfg.inrWait());
        }
        if (promisedDeliveryLatest != null) {
            return promisedDeliveryLatest;
        }
        return t.shippedAt() == null ? null : t.shippedAt().plus(Duration.ofDays(14));
    }

    /** INR 判定结果：AUTO 买家直接选退款或补发；REVIEW 转客服核实。 */
    public enum InrOutcome {
        AUTO,
        REVIEW
    }

    /**
     * @param proof 有签收证明（签名或承运商投递照片，且签收邮编与收货邮编一致）
     */
    public static InrOutcome judgeInr(boolean proof, BuyerRisk risk, Money amount, PolicyConfig cfg) {
        if (proof
                || !risk.low()
                || risk.inrCount90d() >= cfg.inrMaxCount90d()
                || amount.greaterThan(cfg.inrAutoMax())) {
            return InrOutcome.REVIEW;
        }
        return InrOutcome.AUTO;
    }
}
