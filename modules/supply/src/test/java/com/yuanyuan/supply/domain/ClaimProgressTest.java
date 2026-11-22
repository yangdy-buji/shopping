package com.yuanyuan.supply.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.spi.supply.ClaimStatus;
import org.junit.jupiter.api.Test;

/** 索赔状态只前进与结算方式（平台 SPI S9，platform-spi #905）。 */
class ClaimProgressTest {

    @Test
    void statusOnlyMovesForward() {
        assertThat(ClaimProgress.canMove("SUBMITTED", ClaimStatus.PROCESSING)).isTrue();
        assertThat(ClaimProgress.canMove("PROCESSING", ClaimStatus.APPROVED)).isTrue();
        assertThat(ClaimProgress.canMove("APPROVED", ClaimStatus.COMPLETED)).isTrue();
        assertThat(ClaimProgress.canMove("APPROVED", ClaimStatus.PROCESSING)).isFalse(); // 乱序的旧消息
        assertThat(ClaimProgress.canMove("APPROVED", ClaimStatus.REJECTED)).isFalse();
        assertThat(ClaimProgress.canMove("COMPLETED", ClaimStatus.APPROVED)).isFalse();
        assertThat(ClaimProgress.canMove("PROCESSING", ClaimStatus.PROCESSING)).isFalse();
        assertThat(ClaimProgress.canMove("REJECTED", ClaimStatus.PROCESSING)).isTrue(); // 申诉后再处理
        assertThat(ClaimProgress.canMove("CANCELLED", ClaimStatus.APPROVED)).isFalse();
    }

    @Test
    void settlementTypeWaitsForTheRefundAmount() {
        assertThat(ClaimProgress.settlementType("APPROVED", "REFUND", false, false))
                .isNull();
        assertThat(ClaimProgress.settlementType("APPROVED", "REFUND", false, true))
                .isEqualTo("REFUND_TO_BALANCE");
        assertThat(ClaimProgress.settlementType("COMPLETED", "REFUND", true, true))
                .isEqualTo("RECEIVABLE");
        assertThat(ClaimProgress.settlementType("APPROVED", "RESHIP", false, false))
                .isEqualTo("RESHIP");
        assertThat(ClaimProgress.settlementType("REJECTED", "REFUND", false, false))
                .isEqualTo("REJECTED");
        assertThat(ClaimProgress.settlementType("PROCESSING", "REFUND", false, true))
                .isNull();
    }
}
