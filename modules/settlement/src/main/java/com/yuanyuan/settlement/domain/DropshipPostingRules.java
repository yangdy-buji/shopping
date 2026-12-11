package com.yuanyuan.settlement.domain;

import com.yuanyuan.common.Money;
import com.yuanyuan.events.supply.SupplierClaimSettled;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;

/** 直发成本、供应商索赔与预充值的记账规则（平台 SPI S7 / S9；从 {@link PostingRules} 拆出，iteration-5 #889；科目常量仍在 PostingRules）。 */
public final class DropshipPostingRules {

    private DropshipPostingRules() {}

    /** 直发包裹确认成本的凭证来源键（实时与补记共用，uk_source_event 保证每个包裹只记一次）。 */
    public static String dropshipCostSource(String packageNo) {
        return "settlement:dropship-cogs:" + packageNo;
    }

    /** 索赔冲减凭证的来源键（每张索赔只记一次）。 */
    public static String supplierClaimSource(String claimNo) {
        return "settlement:supplier-claim:" + claimNo;
    }

    /** 直发成本的贷方科目：预充值冲减 SUPPLIER_PREPAID，其余（按单付款、账期、线下、旧事件为空）记 PURCHASE_PAYABLE，付款分录随财务登记。 */
    public static String dropshipCostContra(String paymentMode) {
        return PostingRules.PREPAID_WALLET.equals(paymentMode)
                ? PostingRules.SUPPLIER_PREPAID
                : PostingRules.PURCHASE_PAYABLE;
    }

    /**
     * 直发采购单实付（暂存）。{@code lines} 为订单行、平台件数与平台每件成本（两位四舍五入，Σ unitCost × quantity 可能与实付差几分，以实付为准，
     * platform-spi #328）。
     */
    public record DropshipCost(String poNo, String paymentMode, Money actualTotal, List<DropshipCostLine> lines) {}

    public record DropshipCostLine(long itemId, int quantity, Money unitCost) {}

    /** 直发包裹出库（暂存）：订单行 → 平台件数。 */
    public record DropshipPackage(String packageNo, Instant shippedAt, java.util.Map<Long, BigDecimal> quantities) {}

    /**
     * 各行应确认的总成本：unitCost × quantity，尾差（实付 − Σ）记在最后一行，合计恰好等于采购单实付。
     */
    public static java.util.Map<Long, Money> dropshipLineTotals(DropshipCost cost) {
        java.util.Map<Long, Money> out = new java.util.LinkedHashMap<>();
        Money sum = Money.zero(cost.actualTotal().currency());
        Long last = null;
        for (DropshipCostLine l : cost.lines()) {
            Money t = l.unitCost().times(l.quantity());
            out.merge(l.itemId(), t, Money::plus);
            sum = sum.plus(t);
            last = l.itemId();
        }
        if (last != null) {
            out.put(last, out.get(last).plus(cost.actualTotal().minus(sum)));
        }
        return out;
    }

    /**
     * 一个包裹应确认的直发成本：按行累计已发件数分摊，cum 件累计应记 = 行总成本 × min(cum, 行件数) ÷ 行件数（两位四舍五入），本包裹记
     * 「发后累计应记 − 发前累计应记」。所以不论拆成几个包裹、谁先到，补齐全部件数时该行累计恰好等于行总成本（最后一个包裹吃尾差），
     * 全部发完时各包裹合计等于采购单实付。不在采购单里的行、件数为 0 的行不计。
     *
     * @param shippedBefore 同一发货单此前已确认成本的包裹各行累计件数
     */
    public static Money dropshipPackageAmount(
            DropshipCost cost, java.util.Map<Long, BigDecimal> shippedBefore, DropshipPackage pkg) {
        java.util.Map<Long, Money> totals = dropshipLineTotals(cost);
        java.util.Map<Long, BigDecimal> ordered = new java.util.HashMap<>();
        for (DropshipCostLine l : cost.lines()) {
            ordered.merge(l.itemId(), BigDecimal.valueOf(l.quantity()), BigDecimal::add);
        }
        Money amount = Money.zero(cost.actualTotal().currency());
        for (java.util.Map.Entry<Long, BigDecimal> e : pkg.quantities().entrySet()) {
            Money total = totals.get(e.getKey());
            BigDecimal q = ordered.get(e.getKey());
            if (total == null || q == null || q.signum() <= 0 || e.getValue() == null) {
                continue;
            }
            BigDecimal before = shippedBefore.getOrDefault(e.getKey(), BigDecimal.ZERO);
            amount = amount.plus(booked(total, q, before.add(e.getValue()))).minus(booked(total, q, before));
        }
        return amount;
    }

    private static Money booked(Money lineTotal, BigDecimal ordered, BigDecimal cumulative) {
        if (cumulative.signum() <= 0) {
            return Money.zero(lineTotal.currency());
        }
        if (cumulative.compareTo(ordered) >= 0) {
            return lineTotal;
        }
        return Money.of(
                lineTotal.amount().multiply(cumulative).divide(ordered, 2, RoundingMode.HALF_UP), lineTotal.currency());
    }

    /**
     * 直发包裹确认成本（评审页 B6；用户 2026-11-21：按采购单实际成本个别计价、发货时确认，platform-spi #897、#898）：借 DROPSHIP_COGS，
     * 贷 {@link #dropshipCostContra}。金额见 {@link #dropshipPackageAmount}；为 0 返回 null。凭证 COGS / 包裹号（与自营 COGS 同一 bizType，
     * 按包裹号读成本的报表口径不变），来源键 {@link #dropshipCostSource}。
     */
    public static Journal forDropshipShipment(
            DropshipCost cost, java.util.Map<Long, BigDecimal> shippedBefore, DropshipPackage pkg) {
        Money amount = dropshipPackageAmount(cost, shippedBefore, pkg);
        if (amount.isZero()) {
            return null;
        }
        return Journal.of(
                PostingRules.COGS,
                pkg.packageNo(),
                dropshipCostSource(pkg.packageNo()),
                pkg.shippedAt(),
                List.of(
                        Posting.debit(PostingRules.DROPSHIP_COGS, amount),
                        Posting.credit(dropshipCostContra(cost.paymentMode()), amount)));
    }

    /**
     * 供应商索赔结果冲减直发成本（platform-spi #899）：REFUND_TO_BALANCE 借 SUPPLIER_PREPAID，RECEIVABLE 借 SUPPLIER_CLAIM_RECEIVABLE，
     * 贷 DROPSHIP_COGS；补发（RESHIP）、驳回（REJECTED）、未知类型或金额 ≤ 0 返回 null。凭证 SUPPLIER_CLAIM / 索赔单号，来源键
     * {@link #supplierClaimSource}。
     */
    public static Journal forSupplierClaimSettled(String claimNo, String settlementType, Money amount, Instant at) {
        if (amount == null || !amount.isPositive() || settlementType == null) {
            return null;
        }
        String debit = switch (settlementType) {
            case SupplierClaimSettled.REFUND_TO_BALANCE -> PostingRules.SUPPLIER_PREPAID;
            case SupplierClaimSettled.RECEIVABLE -> PostingRules.SUPPLIER_CLAIM_RECEIVABLE;
            default -> null;
        };
        if (debit == null) {
            return null;
        }
        return Journal.of(
                PostingRules.SUPPLIER_CLAIM,
                claimNo,
                supplierClaimSource(claimNo),
                at,
                List.of(Posting.debit(debit, amount), Posting.credit(PostingRules.DROPSHIP_COGS, amount)));
    }

    /** 供应商预充值凭证的 bizType（bizNo = 连接:流水号）。 */
    public static final String SUPPLIER_TOPUP = "SUPPLIER_TOPUP";

    /** 预充值凭证来源键（每条供应商流水只记一次）。 */
    public static String supplierTopUpSource(String bizNo) {
        return "settlement:supplier-topup:" + bizNo;
    }

    /**
     * 供应商预充值到账（用户 2026-11-21 决定 S9-2：按预付账款，platform-spi #909）：借 SUPPLIER_PREPAID、贷 PLATFORM_BANK（财务从平台银行账户向 CJ
     * 钱包充值）。金额 ≤ 0 返回 null。凭证 SUPPLIER_TOPUP / 连接:流水号。
     */
    public static Journal forSupplierTopUp(String bizNo, Money amount, Instant at) {
        if (amount == null || !amount.isPositive()) {
            return null;
        }
        return Journal.of(
                SUPPLIER_TOPUP,
                bizNo,
                supplierTopUpSource(bizNo),
                at,
                List.of(
                        Posting.debit(PostingRules.SUPPLIER_PREPAID, amount),
                        Posting.credit(PostingRules.PLATFORM_BANK, amount)));
    }
}
