package com.yuanyuan.spi.instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.Address;
import com.yuanyuan.spi.SpiContract;
import java.math.BigDecimal;
import java.util.Currency;
import java.util.List;
import org.junit.jupiter.api.Test;

class InstantContractTest {

    private static final Currency CNY = Currency.getInstance("CNY");

    private static InstantParty party(String name, String phone) {
        return new InstantParty(
                name,
                phone,
                new Address("测试路 1 号", null, "杭州市", "浙江省", null, "CN", "余杭区", "330110"),
                new GeoPoint(new BigDecimal("120.01234"), new BigDecimal("30.28765")));
    }

    private static InstantDraft draft(BigDecimal kg) {
        return new InstantDraft(
                party("门店甲", "13800000001"),
                party("买家乙", "13900000002"),
                List.of(new InstantItem("收纳盒", 2, Money.of("19.90", CNY))),
                kg,
                null,
                null,
                null);
    }

    @Test
    void contractIsNamedInstant() {
        SpiContract c = InstantProvider.class.getAnnotation(SpiContract.class);
        assertThat(c.capability()).isEqualTo("instant");
        assertThat(c.version()).isEqualTo("1.0");
    }

    @Test
    void personalDataStaysOutOfToString() {
        InstantDraft d = draft(BigDecimal.ONE);
        var rider = new InstantOrder.Rider("骑手丙", "13700000003", d.to().point());
        var order = new InstantOrder(
                "K1", "C1", InstantStatus.ACCEPTED, InstantCouriers.DADA, rider, null, null, null, "备注 13700000003");
        for (String s : List.of(
                d.toString(),
                new CreateInstantOrderRequest("C1", d, "DADA", null, "1234", "放门口").toString(),
                rider.toString(),
                order.toString())) {
            assertThat(s).doesNotContain("买家乙", "门店甲", "骑手丙", "13800000001", "13900000002", "13700000003", "120.01234");
        }
    }

    @Test
    void invalidRequestsAreRefusedBeforeCallingTheProvider() {
        assertThatIllegalArgumentException().isThrownBy(() -> draft(BigDecimal.ZERO));
        assertThatIllegalArgumentException().isThrownBy(() -> party("甲", " "));
        InstantDraft d = draft(BigDecimal.ONE);
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new CreateInstantOrderRequest("单 1", d, "DADA", null, null, null));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new CreateInstantOrderRequest("C1", d, "DADA", null, "12", null));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new GeoPoint(new BigDecimal("181"), new BigDecimal("30")));
        assertThatIllegalArgumentException().isThrownBy(() -> new InstantCancelResult(false, null, null));
    }

    @Test
    void onlyFinishedStatusesAreTerminal() {
        assertThat(InstantStatus.values())
                .filteredOn(InstantStatus::terminal)
                .containsExactly(
                        InstantStatus.DELIVERED, InstantStatus.RETURNED, InstantStatus.CANCELLED, InstantStatus.FAILED);
    }
}
