package com.yuanyuan.product.application.price;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import com.yuanyuan.product.api.ChangeRequestStatus;
import com.yuanyuan.product.api.GuardrailHit;
import com.yuanyuan.product.api.PriceHint;
import com.yuanyuan.product.api.PriceSellerApi.PriceItem;
import com.yuanyuan.product.api.PriceType;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 批量改价预览（变更 iteration-5 #782）：每个低于 $0.50 的条目都带提示，没有护栏命中的仍是 APPLIED，不变成确认或审批。 */
class PricePreviewHintTest {

    private static PriceItem item(long offerId, String amount) {
        return new PriceItem(offerId, PriceType.REGULAR, Money.usd(amount), null, null);
    }

    @Test
    void lowPriceWithoutGuardrailHitIsListedAsAppliedWithHint() {
        var r = PriceChangeService.previewItem(item(1, "0.30"), List.of(), ChangeRequestStatus.APPLIED)
                .orElseThrow();
        assertThat(r.status()).isEqualTo(ChangeRequestStatus.APPLIED);
        assertThat(r.hits()).isEmpty();
        assertThat(r.hints()).extracting(PriceHint::code).containsExactly(PriceHint.BELOW_CARD_MINIMUM);
    }

    @Test
    void lowPriceWithGuardrailHitKeepsItsStatusAndAddsHint() {
        var r = PriceChangeService.previewItem(
                        item(2, "0.30"), List.of(GuardrailHit.BELOW_COST), ChangeRequestStatus.NEED_CONFIRM)
                .orElseThrow();
        assertThat(r.status()).isEqualTo(ChangeRequestStatus.NEED_CONFIRM);
        assertThat(r.hits()).containsExactly(GuardrailHit.BELOW_COST);
        assertThat(r.hints()).hasSize(1);
    }

    @Test
    void normalPriceWithoutHitIsNotListedAndGuardedOneHasNoHint() {
        assertThat(PriceChangeService.previewItem(item(3, "0.50"), List.of(), ChangeRequestStatus.APPLIED))
                .isEmpty();
        var r = PriceChangeService.previewItem(
                        item(4, "19.99"), List.of(GuardrailHit.DROP_OVER_LIMIT), ChangeRequestStatus.NEED_CONFIRM)
                .orElseThrow();
        assertThat(r.hints()).isEmpty();
    }
}
