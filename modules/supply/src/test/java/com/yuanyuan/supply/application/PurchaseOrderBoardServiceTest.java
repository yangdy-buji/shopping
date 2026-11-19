package com.yuanyuan.supply.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PurchaseOrderBoardServiceTest {

    @Test
    void stageIsTheOnlyPartOfTheAdapterStateThatLeavesTheModule() {
        assertThat(PurchaseOrderBoardService.stage("{\"stage\":\"WAITING_OPERATOR\"}"))
                .isEqualTo("WAITING_OPERATOR");
        assertThat(PurchaseOrderBoardService.stage(
                        "{\"step\":\"AWAIT_PAY\",\"token\":\"secret\",\"ship\":{\"name\":\"Jane\"}}"))
                .isEqualTo("AWAIT_PAY");
        assertThat(PurchaseOrderBoardService.stage("{\"stage\":\"has spaces and a very long value\"}"))
                .isNull();
        assertThat(PurchaseOrderBoardService.stage("{\"cursor\":\"abc\"}")).isNull();
        assertThat(PurchaseOrderBoardService.stage(null)).isNull();
    }
}
