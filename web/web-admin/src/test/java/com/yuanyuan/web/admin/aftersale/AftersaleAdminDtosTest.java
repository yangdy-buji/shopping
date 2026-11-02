package com.yuanyuan.web.admin.aftersale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.aftersale.api.AftersaleQueue;
import com.yuanyuan.aftersale.api.ItemApply;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.web.admin.aftersale.AftersaleAdminDtos.AfsItemAmount;
import com.yuanyuan.web.admin.aftersale.AftersaleAdminDtos.AfsItemInput;
import com.yuanyuan.web.admin.aftersale.AftersaleAdminDtos.AfsMoney;
import java.util.List;
import org.junit.jupiter.api.Test;

class AftersaleAdminDtosTest {

    static void assertInvalid(Runnable r) {
        assertThatThrownBy(r::run)
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(CommonError.COMMON_INVALID_ARGUMENT.code());
    }

    @Test
    void itemsParseIdQuantityAndAmount() {
        List<ItemApply> items = AftersaleAdminDtos.items(
                List.of(new AfsItemInput("11", "2", new AfsMoney("9.50", "USD")), new AfsItemInput(" 12 ", " ", null)));
        assertThat(items.getFirst().itemId()).isEqualTo(11L);
        assertThat(items.getFirst().quantity()).isEqualTo(Quantity.of("2"));
        assertThat(items.getFirst().amount()).isEqualTo(Money.usd("9.50"));
        assertThat(items.getLast().quantity()).isNull();
        assertThat(AftersaleAdminDtos.items(null)).isEmpty();
    }

    @Test
    void invalidQuantityIs400Not500() {
        // review 修复：代客创建 / 卖家主动退款的 quantity 曾直接 Quantity.of，非数字抛 NumberFormatException → 500
        assertInvalid(() -> AftersaleAdminDtos.items(List.of(new AfsItemInput("11", "two", null))));
        assertInvalid(() -> AftersaleAdminDtos.items(List.of(new AfsItemInput("x", "1", null))));
        assertInvalid(() -> new AfsMoney("1.00", "EUR").toMoney());
        assertInvalid(() -> new AfsMoney("abc", null).toMoney());
        assertInvalid(() -> AftersaleAdminDtos.enumOf(AftersaleQueue.class, "NOPE"));
    }

    @Test
    void amountListKeepsOrderAndDefaultsMissingAmountToZero() {
        var list = AftersaleAdminDtos.amountList(
                List.of(new AfsItemAmount("2", new AfsMoney("1.00", null)), new AfsItemAmount("1", null)));
        assertThat(list).extracting(a -> a.itemId()).containsExactly(2L, 1L);
        assertThat(list.getLast().amount()).isEqualTo(Money.zero());
        assertThat(AftersaleAdminDtos.amountList(List.of())).isNull();
        assertThat(AftersaleAdminDtos.qty(Quantity.of("2.000"))).isEqualTo("2");
        assertThat(AftersaleAdminDtos.requestId(" ")).isNotBlank();
        assertThat(AftersaleAdminDtos.requestId("k1")).isEqualTo("k1");
    }
}
