package com.yuanyuan.inventory.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class InventoryDomainTest {

    static BigDecimal d(long v) {
        return BigDecimal.valueOf(v);
    }

    static StockLevels levels(long available, long locked, long committed, long defective, long safety) {
        return new StockLevels(d(available), d(locked), d(committed), d(defective), d(safety));
    }

    @Test
    void allocatableAndInStockUseSafetyStock() {
        StockLevels s = levels(5, 0, 0, 0, 5);
        assertThat(s.allocatable(false)).isEqualByComparingTo("0");
        assertThat(s.allocatable(true)).isEqualByComparingTo("5");
        assertThat(s.inStock()).isFalse();
        assertThat(levels(6, 0, 0, 0, 5).inStock()).isTrue();
        assertThat(levels(3, 0, 0, 0, 5).allocatable(false)).isEqualByComparingTo("0");
    }

    @Test
    void lowStockAndStocktake() {
        assertThat(levels(9, 0, 0, 0, 0).isLow(d(10))).isTrue();
        assertThat(levels(10, 0, 0, 0, 0).isLow(d(10))).isFalse();
        // 后台库存预警（D2）：可售 − 安全库存 ≤ 阈值
        assertThat(levels(12, 0, 0, 0, 2).needsRestock(d(10))).isTrue();
        assertThat(levels(13, 0, 0, 0, 2).needsRestock(d(10))).isFalse();
        assertThat(levels(10, 0, 0, 0, 0).needsRestock(d(10))).isTrue();
        StockLevels s = levels(4, 2, 3, 0, 0);
        assertThat(s.availableAfterStocktake(d(20))).isEqualByComparingTo("15");
        assertThat(s.availableAfterStocktake(d(1))).isEqualByComparingTo("0");
    }

    @Test
    void deltasMoveQuantitiesBetweenBuckets() {
        StockLevels s = levels(10, 0, 0, 0, 0);
        s = s.apply(StockDelta.lock(d(3)));
        assertThat(s).isEqualTo(levels(7, 3, 0, 0, 0));
        s = s.apply(StockDelta.deduct(d(2)));
        assertThat(s).isEqualTo(levels(7, 1, 2, 0, 0));
        s = s.apply(StockDelta.unlock(d(1)));
        assertThat(s).isEqualTo(levels(8, 0, 2, 0, 0));
        s = s.apply(StockDelta.ship(d(1)));
        assertThat(s).isEqualTo(levels(8, 0, 1, 0, 0));
        s = s.apply(StockDelta.releaseCommitted(d(1), false));
        assertThat(s).isEqualTo(levels(8, 0, 0, 1, 0));
        s = s.apply(StockDelta.returnInbound(d(2), true)).apply(StockDelta.returnInbound(d(1), false));
        assertThat(s).isEqualTo(levels(10, 0, 0, 2, 0));
        s = s.apply(StockDelta.reshipDeduct(d(4))).apply(StockDelta.releaseCommitted(d(1), true));
        assertThat(s).isEqualTo(levels(7, 0, 3, 2, 0));
        assertThat(s.apply(StockDelta.lock(d(8))).isValid()).isFalse();
        assertThat(s.withSafetyStock(d(7)).inStock()).isFalse();
    }

    @Test
    void adjustmentTypesValidateAndComputeDeltas() {
        StockLevels s = levels(10, 2, 3, 4, 0);
        assertThat(AdjustmentType.INBOUND.delta(s, d(5))).isEqualTo(StockDelta.available(d(5)));
        assertThat(AdjustmentType.ADJUST.delta(s, d(-5))).isEqualTo(StockDelta.available(d(-5)));
        assertThat(AdjustmentType.STOCKTAKE.delta(s, d(20)).available()).isEqualByComparingTo("5");
        assertThat(s.apply(AdjustmentType.DAMAGE.delta(s, d(2)))).isEqualTo(levels(8, 2, 3, 6, 0));
        assertThat(s.apply(AdjustmentType.SCRAP.delta(s, d(4)))).isEqualTo(levels(10, 2, 3, 0, 0));
        assertThat(AdjustmentType.RTV.bizType()).isEqualTo(StockBizType.RTV);
        assertThat(AdjustmentType.RTV.isDisposal()).isTrue();
        assertThat(AdjustmentType.DAMAGE.isDisposal()).isFalse();
        assertThat(AdjustmentType.INBOUND.bizType()).isEqualTo(StockBizType.ADJUST);
        assertThat(AdjustmentType.parse("STOCKTAKE")).isEqualTo(AdjustmentType.STOCKTAKE);

        AdjustmentType.ADJUST.validate(d(-3), null);
        AdjustmentType.STOCKTAKE.validate(d(0), null);
        AdjustmentType.INBOUND.validate(d(3), new BigDecimal("1.50"));
        assertThatThrownBy(() -> AdjustmentType.INBOUND.validate(d(3), null)).isInstanceOf(BizException.class);
        // 期初库存（变更 iteration-4 #405）：数量可为 0（只定价），单价必填；与 INBOUND 同样按单价收货
        AdjustmentType.OPENING.validate(d(0), new BigDecimal("2.00"));
        assertThatThrownBy(() -> AdjustmentType.OPENING.validate(d(1), null)).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> AdjustmentType.OPENING.validate(d(-1), BigDecimal.ONE))
                .isInstanceOf(BizException.class);
        assertThat(AdjustmentType.OPENING.delta(s, d(4))).isEqualTo(StockDelta.available(d(4)));
        assertThat(AdjustmentType.OPENING.bizType()).isEqualTo(StockBizType.ADJUST);
        assertThat(AdjustmentType.OPENING.isCostReceipt()).isTrue();
        assertThat(AdjustmentType.INBOUND.isCostReceipt()).isTrue();
        assertThat(AdjustmentType.STOCKTAKE.isCostReceipt()).isFalse();
        assertThatThrownBy(() -> AdjustmentType.ADJUST.validate(d(0), null)).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> AdjustmentType.DAMAGE.validate(d(-1), null)).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> AdjustmentType.ADJUST.validate(new BigDecimal("1.5"), null))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> AdjustmentType.parse("NOPE")).isInstanceOf(BizException.class);
        assertThat(AdjustmentType.isWhole(new BigDecimal("2.000"))).isTrue();
    }

    @Test
    void allocationStatusGuard() {
        AllocationStatus.LOCKED.require(AllocationStatus.LOCKED, AllocationStatus.DEDUCTED);
        assertThatThrownBy(() -> AllocationStatus.RELEASED.require(AllocationStatus.LOCKED))
                .isInstanceOf(BizException.class)
                .hasFieldOrPropertyWithValue("code", "INV_ALLOCATION_STATE");
    }

    static RuleChainSourcing.Line line(long item, String type, long offer, long qty) {
        boolean gift = type.equals("GIFT");
        return new RuleChainSourcing.Line("O1", item, gift, gift ? 1L : null, offer, d(qty), null, Set.of(), null);
    }

    /** 只有一个候选仓（迭代 1 单仓行为）。 */
    static RuleChainSourcing.Plan single(List<RuleChainSourcing.Line> lines, Map<Long, BigDecimal> stock) {
        RuleChainSourcing.Site site =
                new RuleChainSourcing.Site(1, "OAK1", true, 1, true, 100, stock, stock, Map.of(), Set.of(), Set.of());
        return RuleChainSourcing.plan(new RuleChainSourcing.Request(lines, List.of(site), List.of(), 3, false));
    }

    @Test
    void sourcingAllocatesGoodsBeforeGifts() {
        // 赠品与主商品同一 offer：先满足主商品
        var plan = single(List.of(line(2, "GIFT", 100, 1), line(1, "GOODS", 100, 2)), Map.of(100L, d(2)));
        assertThat(plan.allocations()).extracting(a -> a.line().itemId()).containsExactly(1L);
        assertThat(plan.onlyGiftShort()).isTrue();
        assertThat(plan.fulfilled()).isFalse();
        assertThat(plan.giftShortages().get(0).allocatable()).isEqualByComparingTo("0");
    }

    @Test
    void sourcingReportsGoodsShortageAndMissingRows() {
        var plan = single(List.of(line(1, "GOODS", 100, 3), line(2, "GOODS", 200, 1)), Map.of(100L, d(2)));
        assertThat(plan.goodsShortages()).hasSize(2);
        assertThat(plan.onlyGiftShort()).isFalse();
        var ok = single(List.of(line(1, "GOODS", 100, 2)), Map.of(100L, d(2)));
        assertThat(ok.fulfilled()).isTrue();
    }
}
