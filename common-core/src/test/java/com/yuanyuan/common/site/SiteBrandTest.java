package com.yuanyuan.common.site;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** 站点品牌（用户 2026-12-17：品牌按业务身份配置）。 */
class SiteBrandTest {

    @AfterEach
    void reset() {
        SiteBrand.resetForTest();
    }

    @Test
    void defaultsToUsSiteUntilInitialized() {
        assertThat(SiteBrand.initialized()).isFalse();
        assertThat(SiteBrand.name()).isEqualTo("VS Goods");
        assertThat(SiteBrand.wordmark()).isEqualTo("vsgoods.com");
    }

    @Test
    void initializedValuesAreUsedAndWordmarkFallsBackToName() {
        SiteBrand.initialize(" 共帆优选 ", " ");
        assertThat(SiteBrand.initialized()).isTrue();
        assertThat(SiteBrand.name()).isEqualTo("共帆优选");
        assertThat(SiteBrand.wordmark()).isEqualTo("共帆优选");
    }

    @Test
    void sameValuesTwiceAreFineButOtherValuesAreRefused() {
        SiteBrand.initialize("VS Goods", "vsgoods.com");
        SiteBrand.initialize("VS Goods", "vsgoods.com");
        assertThatThrownBy(() -> SiteBrand.initialize("VS Mall", "vsshop.cn"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already initialized as VS Goods");
    }

    @Test
    void blankOrTooLongNamesAreRejected() {
        assertThatThrownBy(() -> SiteBrand.initialize(" ", null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SiteBrand.initialize("x".repeat(65), null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(SiteBrand.initialized()).isFalse();
    }
}
