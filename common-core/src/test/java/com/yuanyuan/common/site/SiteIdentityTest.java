package com.yuanyuan.common.site;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** 进程级站点身份（中国站设计 §5.3 第 1 条，变更 cn-#3）。 */
class SiteIdentityTest {

    @AfterEach
    void reset() {
        SiteIdentity.resetForTest();
    }

    @Test
    void defaultsToTheUsSiteUntilInitialized() {
        SiteIdentity.resetForTest();
        assertThat(SiteIdentity.initialized()).isFalse();
        assertThat(SiteIdentity.code()).isEqualTo("vsmall.2c");
        assertThat(SiteIdentity.self()).isEqualTo("self.vsmall.2c");
        assertThat(SiteIdentity.dropshipSelf()).isEqualTo("dropship.self.vsmall.2c");
    }

    @Test
    void initializedValueDrivesDerivedCodes() {
        SiteIdentity.initialize(" vsshop.2c ");
        assertThat(SiteIdentity.initialized()).isTrue();
        assertThat(SiteIdentity.code()).isEqualTo("vsshop.2c");
        assertThat(SiteIdentity.self()).isEqualTo("self.vsshop.2c");
        assertThat(SiteIdentity.dropshipSelf()).isEqualTo("dropship.self.vsshop.2c");
        assertThat(SiteIdentity.inSite("voucher.self.vsshop.2c")).isTrue();
        assertThat(SiteIdentity.inSite("vsshop.2c")).isTrue();
        assertThat(SiteIdentity.inSite("self.vsmall.2c")).isFalse();
        assertThat(SiteIdentity.inSite("xvsshop.2c")).isFalse();
        assertThat(SiteIdentity.inSite(null)).isFalse();
    }

    @Test
    void sameValueTwiceIsFineButAnotherValueIsRefused() {
        SiteIdentity.initialize("vsmall.2c");
        SiteIdentity.initialize("vsmall.2c");
        assertThatThrownBy(() -> SiteIdentity.initialize("vsshop.2c"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already initialized as vsmall.2c");
        assertThat(SiteIdentity.code()).isEqualTo("vsmall.2c");
    }

    @Test
    void malformedCodesAreRejected() {
        for (String bad : new String[] {"vsmall", "self.vsmall.2c", "VSMALL.2c", "vsmall.", ".2c", ""}) {
            assertThatThrownBy(() -> SiteIdentity.initialize(bad)).as(bad).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(SiteIdentity.initialized()).isFalse();
    }
}
