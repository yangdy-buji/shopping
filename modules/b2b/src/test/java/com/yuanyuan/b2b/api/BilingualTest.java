package com.yuanyuan.b2b.api;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 双语字段：中英文两边都要有内容才算完整。 */
class BilingualTest {

    @Test
    void completeNeedsBothSidesNonBlank() {
        assertThat(new Bilingual("a", "甲").complete()).isTrue();
        assertThat(new Bilingual("a", " ").complete()).isFalse();
        assertThat(new Bilingual(" ", "甲").complete()).isFalse();
        assertThat(new Bilingual(null, "甲").complete()).isFalse();
        assertThat(new Bilingual("a", null).complete()).isFalse();
    }
}
