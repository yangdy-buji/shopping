package com.yuanyuan.supply.domain;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 供应商余额流水对账（平台 SPI S9，供应链页「7. 对账 · 资金」；platform-spi #907）。纯函数：给定一个连接一个业务日的采购单、已结退款索赔、流水，
 * 以及该连接全部已知的采购与索赔引用，算出差异。
 *
 * <ol>
 *   <li>当日受理的采购单：实付应等于引用它（采购单号或其供应商订单 id）的 ORDER_PAYMENT 流水合计的绝对值；没有流水 PO_UNPAID，金额不等 AMOUNT_MISMATCH
 *   <li>当日结算的退回余额索赔：赔付金额应等于引用它（供应商索赔单 id 或平台索赔单号）的 CLAIM_REFUND 流水合计；不等或没有 CLAIM_UNREFUNDED
 *   <li>当日的 ORDER_PAYMENT / CLAIM_REFUND 流水引用不到本地任何采购单 / 索赔（如在供应商后台手工下的单）：WALLET_ONLY
 * </ol>
 */
public final class WalletRecon {

    public static final String PO_UNPAID = "PO_UNPAID";
    public static final String AMOUNT_MISMATCH = "AMOUNT_MISMATCH";
    public static final String CLAIM_UNREFUNDED = "CLAIM_UNREFUNDED";
    public static final String WALLET_ONLY = "WALLET_ONLY";

    /** @param refs 采购单号与它的全部供应商订单 id */
    public record Po(String poNo, Set<String> refs, BigDecimal actualTotal) {}

    /** @param refs 平台索赔单号与供应商索赔单 id */
    public record Claim(String claimNo, Set<String> refs, BigDecimal settledAmount) {}

    /** @param type WalletTxnType 名称 */
    public record Txn(String extTxnId, String type, BigDecimal amount, String refOrder, String refClaim) {}

    /** @param refType PO / CLAIM / TXN */
    public record Diff(String type, String refType, String refId, BigDecimal expected, BigDecimal actual) {}

    private WalletRecon() {}

    /**
     * @param pos 当日受理的采购单
     * @param claims 当日结算、退回余额的索赔
     * @param txns 当日流水
     * @param knownOrderRefs 该连接全部采购单的单号与供应商订单 id（判断 WALLET_ONLY）
     * @param knownClaimRefs 该连接全部索赔的单号与供应商索赔单 id
     * @param paymentsAnyDay 匹配采购单与索赔时用的流水（含前后各一天：付款与受理、退款与结算可能跨业务日）
     */
    public static List<Diff> diff(
            List<Po> pos,
            List<Claim> claims,
            List<Txn> txns,
            Set<String> knownOrderRefs,
            Set<String> knownClaimRefs,
            List<Txn> paymentsAnyDay) {
        List<Diff> out = new ArrayList<>();
        for (Po p : pos) {
            BigDecimal paid = BigDecimal.ZERO;
            boolean any = false;
            for (Txn t : paymentsAnyDay) {
                if ("ORDER_PAYMENT".equals(t.type()) && p.refs().contains(t.refOrder())) {
                    paid = paid.add(t.amount().abs());
                    any = true;
                }
            }
            if (!any) {
                out.add(new Diff(PO_UNPAID, "PO", p.poNo(), p.actualTotal(), BigDecimal.ZERO));
            } else if (paid.compareTo(p.actualTotal()) != 0) {
                out.add(new Diff(AMOUNT_MISMATCH, "PO", p.poNo(), p.actualTotal(), paid));
            }
        }
        for (Claim c : claims) {
            BigDecimal refunded = BigDecimal.ZERO;
            for (Txn t : paymentsAnyDay) {
                if ("CLAIM_REFUND".equals(t.type()) && (c.refs().contains(t.refClaim()))) {
                    refunded = refunded.add(t.amount());
                }
            }
            if (refunded.compareTo(c.settledAmount()) != 0) {
                out.add(new Diff(CLAIM_UNREFUNDED, "CLAIM", c.claimNo(), c.settledAmount(), refunded));
            }
        }
        Set<String> seen = new HashSet<>();
        for (Txn t : txns) {
            boolean orphan = ("ORDER_PAYMENT".equals(t.type()) && !knownOrderRefs.contains(t.refOrder()))
                    || ("CLAIM_REFUND".equals(t.type()) && !knownClaimRefs.contains(t.refClaim()));
            if (orphan && seen.add(t.extTxnId())) {
                out.add(new Diff(WALLET_ONLY, "TXN", t.extTxnId(), null, t.amount()));
            }
        }
        return out;
    }
}
