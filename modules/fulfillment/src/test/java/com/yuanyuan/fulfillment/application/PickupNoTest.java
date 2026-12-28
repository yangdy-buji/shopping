package com.yuanyuan.fulfillment.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 取货号与序号互换（cn-#144）：每个字母 999 号，跳过易混的 I 与 O。 */
class PickupNoTest {

    @Test
    void numbersRollOverToTheNextLetterAndParseBack() {
        assertThat(PickupDesk.no(null)).isNull();
        assertThat(PickupDesk.no(0)).isEqualTo("A-001");
        assertThat(PickupDesk.no(998)).isEqualTo("A-999");
        assertThat(PickupDesk.no(999)).isEqualTo("B-001");
        assertThat(PickupDesk.no(8 * 999)).isEqualTo("J-001");
        for (int seq : new int[] {0, 11, 998, 999, 24 * 999 - 1}) {
            assertThat(PickupDesk.parseNo(PickupDesk.no(seq))).isEqualTo(seq);
        }
        assertThat(PickupDesk.parseNo(" a012 ")).isEqualTo(11);
        assertThat(PickupDesk.parseNo("A-000")).isNull();
        assertThat(PickupDesk.parseNo("I-001")).isNull();
        assertThat(PickupDesk.parseNo("S213681724064")).isNull();
    }
}
