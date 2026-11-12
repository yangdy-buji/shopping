package com.yuanyuan.aftersale.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.aftersale.domain.RefundMath;
import com.yuanyuan.aftersale.domain.RefundMath.LineFacts;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.pricing.core.ItemType;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class RefundByQuantityTest {

    static Money usd(String v) {
        return Money.usd(new BigDecimal(v));
    }

    /** 申请页按件预估（变更 iteration-5 #744）：与 apply 同一算法，向下取整到分，剩余全部件数取行余额（消除尾差）。 */
    @Test
    void estimatesEachQuantityWithTheApplyAlgorithm() {
        LineFacts l = new LineFacts(
                12L, ItemType.GOODS, null, Quantity.of(3), Quantity.ZERO, usd("10.00"), usd("0.00"), List.of());
        List<Money> r = BuyerAftersaleService.refundByQuantity(l);
        assertThat(r).containsExactly(usd("3.33"), usd("6.66"), usd("10.00"));
        for (int q = 1; q <= 3; q++) {
            assertThat(r.get(q - 1)).isEqualTo(RefundMath.quantityCap(l, Quantity.of(q)));
        }
        // 已退 2 件后只剩 1 件：取行余额
        LineFacts after = new LineFacts(
                12L, ItemType.GOODS, null, Quantity.of(3), Quantity.of(2), usd("10.00"), usd("6.66"), List.of());
        assertThat(BuyerAftersaleService.refundByQuantity(after)).containsExactly(usd("3.34"));
        // 已全部退完：空
        LineFacts done = new LineFacts(
                12L, ItemType.GOODS, null, Quantity.of(3), Quantity.of(3), usd("10.00"), usd("10.00"), List.of());
        assertThat(BuyerAftersaleService.refundByQuantity(done)).isEmpty();
    }

    @Test
    void capsTheList() {
        LineFacts many = new LineFacts(
                1L, ItemType.GOODS, null, Quantity.of(500), Quantity.ZERO, usd("500.00"), usd("0.00"), List.of());
        assertThat(BuyerAftersaleService.refundByQuantity(many)).hasSize(BuyerAftersaleService.MAX_ESTIMATED_QUANTITY);
    }
}
