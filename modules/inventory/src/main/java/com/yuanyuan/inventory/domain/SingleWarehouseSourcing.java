package com.yuanyuan.inventory.domain;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 选仓第 0 步“只有一个候选仓”（库存与仓储“选仓规则”）：一期只配一个默认仓，选仓到这一步结束。
 * 先只用 GOODS 行按顺序分配，再分配 GIFT 行（与主商品同仓，即同一个仓），不足记为赠品缺货。
 * 多仓的资格过滤、整单优先、就近等规则链（RuleChainSourcingStrategy）随迭代 2 多仓拆单实现。
 */
public final class SingleWarehouseSourcing {

    private SingleWarehouseSourcing() {}

    /** @param itemType GOODS / GIFT */
    public record Line(
            String orderNo, long itemId, String itemType, Long parentItemId, long offerId, BigDecimal quantity) {
        public boolean isGift() {
            return "GIFT".equals(itemType);
        }
    }

    public record Shortage(Line line, BigDecimal allocatable) {}

    public record Plan(List<Line> allocated, List<Shortage> goodsShortages, List<Shortage> giftShortages) {
        public boolean fulfilled() {
            return goodsShortages.isEmpty() && giftShortages.isEmpty();
        }

        /** 只缺赠品：交易提示“赠品已送完”，不按整单缺货处理。 */
        public boolean onlyGiftShort() {
            return goodsShortages.isEmpty() && !giftShortages.isEmpty();
        }
    }

    /**
     * @param allocatableByOffer 该仓各 offer 的可分配量（可售 − 安全库存）；没有库存行的 offer 不在 map 中，按 0 处理
     */
    public static Plan plan(List<Line> lines, Map<Long, BigDecimal> allocatableByOffer) {
        Map<Long, BigDecimal> remaining = new HashMap<>(allocatableByOffer);
        List<Line> allocated = new ArrayList<>();
        List<Shortage> goods = new ArrayList<>();
        List<Shortage> gifts = new ArrayList<>();
        for (boolean giftPass : new boolean[] {false, true}) {
            for (Line l : lines) {
                if (l.isGift() != giftPass) {
                    continue;
                }
                BigDecimal left = remaining.getOrDefault(l.offerId(), BigDecimal.ZERO);
                if (left.compareTo(l.quantity()) >= 0) {
                    remaining.put(l.offerId(), left.subtract(l.quantity()));
                    allocated.add(l);
                } else {
                    (giftPass ? gifts : goods).add(new Shortage(l, left));
                }
            }
        }
        return new Plan(allocated, goods, gifts);
    }
}
