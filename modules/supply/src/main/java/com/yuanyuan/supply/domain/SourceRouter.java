package com.yuanyuan.supply.domain;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * 货源路由（纯函数，卡 S3 步骤 5；设计变更 platform-spi #324）：给一张发货单的行选一个供应商。
 *
 * <ul>
 *   <li>候选绑定：启用、货源变体与供应商都可用、虚拟仓等于发货单的仓（库存已在该仓预占，换到别的仓会让库存记账出错，跨仓改派不在本卡范围）、
 *       不在排除集合里（已被拒过的绑定，或账号被封的供应商的全部绑定）；
 *   <li>同一供应商 + 同一虚拟仓的行合并为一个采购单：只选能覆盖发货单全部行的供应商；每行取该供应商下 priority 最小（再按绑定 id）的绑定；
 *   <li>供应商之间按所选绑定的最小 priority、再按供应商 id 排序取第一个；
 *   <li>货源件数 = 平台件数 × pack_qty；预期总额 = Σ 货源件数 × 变体成本；可接受上限 = 预期总额 ×（1 + maxOverrun），保留两位小数（四舍五入）。
 * </ul>
 */
public final class SourceRouter {

    /** 发货单的一行。 */
    public record DemandLine(long itemId, long offerId, int quantity) {}

    /** 一个候选绑定（含变体成本与可用性）。 */
    public record Candidate(
            long bindingId,
            long supplierId,
            long offerId,
            long sourceVariantId,
            String extVariantId,
            int packQty,
            int priority,
            long warehouseId,
            boolean usable,
            Money unitCost) {}

    /** 路由到的一行。 */
    public record RoutedLine(DemandLine demand, Candidate source, int sourceQty, Money lineCost) {}

    /** 路由结果。 */
    public record Route(long supplierId, List<RoutedLine> lines, Money expectedTotal, Money maxAcceptableTotal) {}

    private SourceRouter() {}

    /**
     * @param excludedBindings 不再使用的绑定（换源时为已试过的）
     * @param excludedSuppliers 不再使用的供应商（账号被封、停用）
     */
    public static Optional<Route> route(
            long warehouseId,
            List<DemandLine> demand,
            List<Candidate> candidates,
            Set<Long> excludedBindings,
            Set<Long> excludedSuppliers,
            BigDecimal maxOverrun) {
        if (demand.isEmpty()) {
            return Optional.empty();
        }
        Map<Long, List<Candidate>> bySupplier = new TreeMap<>();
        for (Candidate c : candidates) {
            if (c.usable()
                    && c.warehouseId() == warehouseId
                    && c.packQty() > 0
                    && !excludedBindings.contains(c.bindingId())
                    && !excludedSuppliers.contains(c.supplierId())) {
                bySupplier
                        .computeIfAbsent(c.supplierId(), k -> new ArrayList<>())
                        .add(c);
            }
        }
        Route best = null;
        int bestPriority = Integer.MAX_VALUE;
        for (Map.Entry<Long, List<Candidate>> e : bySupplier.entrySet()) {
            Map<Long, Candidate> chosen = new LinkedHashMap<>();
            boolean covers = true;
            for (DemandLine d : demand) {
                Optional<Candidate> pick = e.getValue().stream()
                        .filter(c -> c.offerId() == d.offerId())
                        .min(Comparator.comparingInt(Candidate::priority).thenComparingLong(Candidate::bindingId));
                if (pick.isEmpty()) {
                    covers = false;
                    break;
                }
                chosen.put(d.itemId(), pick.get());
            }
            if (!covers) {
                continue;
            }
            int priority =
                    chosen.values().stream().mapToInt(Candidate::priority).min().orElse(Integer.MAX_VALUE);
            if (best == null || priority < bestPriority) {
                best = build(e.getKey(), demand, chosen, maxOverrun);
                bestPriority = priority;
            }
        }
        return Optional.ofNullable(best);
    }

    private static Route build(
            long supplierId, List<DemandLine> demand, Map<Long, Candidate> chosen, BigDecimal maxOverrun) {
        List<RoutedLine> lines = new ArrayList<>();
        Money total = null;
        for (DemandLine d : demand) {
            Candidate c = chosen.get(d.itemId());
            int qty = Math.multiplyExact(d.quantity(), c.packQty());
            Money cost = c.unitCost().times(qty);
            lines.add(new RoutedLine(d, c, qty, cost));
            total = total == null ? cost : total.plus(cost);
        }
        return new Route(supplierId, List.copyOf(lines), total, maxAcceptable(total, maxOverrun));
    }

    /** 可接受上限 = 预期 ×（1 + overrun），两位小数四舍五入；overrun 为负按 0。 */
    public static Money maxAcceptable(Money expected, BigDecimal overrun) {
        BigDecimal r = overrun == null || overrun.signum() < 0 ? BigDecimal.ZERO : overrun;
        BigDecimal amount = expected.amount().multiply(BigDecimal.ONE.add(r)).setScale(2, RoundingMode.HALF_UP);
        return Money.of(amount, expected.currency());
    }
}
