package com.yuanyuan.settlement.domain;

import com.yuanyuan.common.Money;
import com.yuanyuan.events.fulfillment.PackageLineBrief;
import com.yuanyuan.events.fulfillment.PackageShipped;
import com.yuanyuan.events.inventory.ReturnRestocked;
import com.yuanyuan.events.inventory.StockValueChanged;
import java.time.Instant;
import java.util.List;

/** 成本与库存的记账规则：自营出库 COGS、退货入仓冲回、库存价值变动、期初估值补记（从 {@link PostingRules} 拆出，iteration-5 #889；科目常量仍在 PostingRules）。 */
public final class InventoryPostingRules {

    private InventoryPostingRules() {}

    /**
     * 自营 COGS（资金与结算 §5 SELF_COGS / INVENTORY_ASSET；检查表 D3，变更 iteration-4 #400）：包裹出库（PackageShipped）按各行库存出库流水的
     * 移动加权成本借 SELF_COGS、贷 INVENTORY_ASSET。只记自营（sellerId = 1）；无成本的行不计入（合计为 0 返回 null，不出凭证）。
     * 凭证 bizType = COGS，bizNo = 包裹号。
     */
    public static Journal forShipmentCost(PackageShipped e) {
        if (e.sellerId() != PostingRules.SELF_SELLER_ID || e.lines() == null) {
            return null;
        }
        Money total = null;
        for (PackageLineBrief l : e.lines()) {
            if (l.cost() != null) {
                total = total == null ? l.cost() : total.plus(l.cost());
            }
        }
        if (total == null || !total.isPositive()) {
            return null;
        }
        return Journal.of(
                PostingRules.COGS,
                e.packageNo(),
                e.eventId(),
                e.occurredAt(),
                List.of(
                        Posting.debit(PostingRules.SELF_COGS, total),
                        Posting.credit(PostingRules.INVENTORY_ASSET, total)));
    }

    /**
     * 退货入仓冲回 COGS（资金与结算 §5“退货验收为可售时反向冲回”）：ReturnRestocked 且 resellable 时按原出库成本借 INVENTORY_ASSET、贷 SELF_COGS；
     * 残次退货不冲回（成本留在 COGS 作为损失），无成本或非自营返回 null。凭证 bizType = COGS，bizNo = 售后单号。
     */
    public static Journal forReturnRestocked(ReturnRestocked e) {
        return forReturnRestocked(e, PostingRules.SELF_COGS);
    }

    /**
     * 直发退货（成本来源为供应商采购单，平台 SPI S11，platform-spi #926）：该行的直发成本已出过凭证时冲 DROPSHIP_COGS；还没有出过（开关
     * settlement.dropship-cost 关闭、待补记，或开关启用前的旧单）时没有可冲的成本，贷 INVENTORY_GAIN_LOSS——库存已按该成本计价，存货科目必须同步。
     */
    public static Journal forDropshipReturnRestocked(ReturnRestocked e, boolean cogsBooked) {
        return forReturnRestocked(e, cogsBooked ? PostingRules.DROPSHIP_COGS : PostingRules.INVENTORY_GAIN_LOSS);
    }

    private static Journal forReturnRestocked(ReturnRestocked e, String contra) {
        if (e.sellerId() != PostingRules.SELF_SELLER_ID
                || !e.resellable()
                || e.cost() == null
                || !e.cost().isPositive()) {
            return null;
        }
        return Journal.of(
                PostingRules.COGS,
                e.aftersaleNo(),
                e.eventId(),
                e.occurredAt(),
                List.of(Posting.debit(PostingRules.INVENTORY_ASSET, e.cost()), Posting.credit(contra, e.cost())));
    }

    /**
     * 库存价值变动（永续盘存，切片 D2，变更 iteration-4 #403–#406）：StockValueChanged 各行带符号的金额（正 = 库存增加）借 / 贷 INVENTORY_ASSET，
     * 对方科目按行的 reason：PURCHASE → PURCHASE_PAYABLE；OPENING → OPENING_BALANCE_EQUITY；COUNT、DAMAGE → INVENTORY_GAIN_LOSS；
     * COST_ADOPTION → 期初录入（source = OPENING）时 OPENING_BALANCE_EQUITY，其他 INVENTORY_GAIN_LOSS。同一对方科目的增加与减少分别汇总。
     * 只记自营；合计全为 0 返回 null。凭证 bizType = INVENTORY，bizNo = 调整单号或售后单号。
     */
    public static Journal forStockValue(StockValueChanged e) {
        if (e.sellerId() != PostingRules.SELF_SELLER_ID
                || e.lines() == null
                || e.lines().isEmpty()) {
            return null;
        }
        java.util.Map<String, Money> increases = new java.util.LinkedHashMap<>();
        java.util.Map<String, Money> decreases = new java.util.LinkedHashMap<>();
        for (StockValueChanged.Line l : e.lines()) {
            if (l.amount() == null || l.amount().isZero()) {
                continue;
            }
            String contra = inventoryContra(e.source(), l.reason());
            (l.amount().isPositive() ? increases : decreases).merge(contra, l.amount(), Money::plus);
        }
        java.util.List<Posting> ps = new java.util.ArrayList<>();
        increases.forEach((contra, m) -> {
            ps.add(Posting.debit(PostingRules.INVENTORY_ASSET, m));
            ps.add(Posting.credit(contra, m));
        });
        decreases.forEach((contra, m) -> {
            ps.add(Posting.debit(contra, m.negate()));
            ps.add(Posting.credit(PostingRules.INVENTORY_ASSET, m.negate()));
        });
        if (ps.isEmpty()) {
            return null;
        }
        return Journal.of(PostingRules.INVENTORY, e.bizNo(), e.eventId(), e.occurredAt(), ps);
    }

    /** 期初库存估值补记的凭证业务号与固定来源键（uk_source_event 保证全库只记一次，变更 iteration-5 #726）。 */
    public static final String OPENING_VALUATION_BIZ_NO = "OPENING-VALUATION";

    public static final String OPENING_VALUATION_SOURCE = "settlement:opening-inventory-valuation:v1";

    /**
     * 期初库存估值补记（UAT E20，变更 iteration-5 #726）：切片 D2 上线前的库存变动没有凭证，INVENTORY_ASSET 余额少了上线时点的在库价值。
     * 金额由报表按数据算出（正 = 库存账面需增加）：正数借 INVENTORY_ASSET、贷 OPENING_BALANCE_EQUITY，负数反向；0 或空不出凭证。
     * 凭证 INVENTORY / OPENING-VALUATION，来源键固定，凭证日期为记账当时（不倒签，已出过的日报与余额快照不变）。
     */
    public static Journal forOpeningValuation(Money amount, Instant at) {
        if (amount == null || amount.isZero()) {
            return null;
        }
        List<Posting> ps = amount.isPositive()
                ? List.of(
                        Posting.debit(PostingRules.INVENTORY_ASSET, amount),
                        Posting.credit(PostingRules.OPENING_BALANCE_EQUITY, amount))
                : List.of(
                        Posting.debit(PostingRules.OPENING_BALANCE_EQUITY, amount.negate()),
                        Posting.credit(PostingRules.INVENTORY_ASSET, amount.negate()));
        return Journal.of(PostingRules.INVENTORY, OPENING_VALUATION_BIZ_NO, OPENING_VALUATION_SOURCE, at, ps);
    }

    static String inventoryContra(String source, String reason) {
        if (reason == null) {
            return PostingRules.INVENTORY_GAIN_LOSS;
        }
        return switch (reason) {
            case StockValueChanged.PURCHASE -> PostingRules.PURCHASE_PAYABLE;
            case StockValueChanged.OPENING -> PostingRules.OPENING_BALANCE_EQUITY;
            case StockValueChanged.COST_ADOPTION ->
                StockValueChanged.OPENING.equals(source)
                        ? PostingRules.OPENING_BALANCE_EQUITY
                        : PostingRules.INVENTORY_GAIN_LOSS;
            default -> PostingRules.INVENTORY_GAIN_LOSS;
        };
    }
}
