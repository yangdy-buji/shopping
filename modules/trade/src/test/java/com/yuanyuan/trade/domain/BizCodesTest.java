package com.yuanyuan.trade.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 父单级事件的业务身份取子单身份的最近公共祖先（平台 SPI 计划 A3，变更 platform-spi #11）。 */
class BizCodesTest {

    @Test
    void sameIdentityIsKept() {
        assertThat(BizCodes.commonAncestor(List.of("self.vsmall.2c", "self.vsmall.2c")))
                .isEqualTo("self.vsmall.2c");
        assertThat(BizCodes.commonAncestor(List.of("voucher.self.vsmall.2c"))).isEqualTo("voucher.self.vsmall.2c");
    }

    @Test
    void mixedPhysicalAndVoucherGivesSellerIdentity() {
        assertThat(BizCodes.commonAncestor(List.of("self.vsmall.2c", "voucher.self.vsmall.2c")))
                .isEqualTo("self.vsmall.2c");
        assertThat(BizCodes.commonAncestor(List.of("voucher.self.vsmall.2c", "credential.self.vsmall.2c")))
                .isEqualTo("self.vsmall.2c");
        assertThat(BizCodes.commonAncestor(List.of("dropship.self.vsmall.2c", "s1024.vsmall.2c")))
                .isEqualTo("vsmall.2c");
    }

    @Test
    void blanksAreIgnoredAndDisjointRootsGiveEmpty() {
        assertThat(BizCodes.commonAncestor(Arrays.asList("", null, "self.vsmall.2c")))
                .isEqualTo("self.vsmall.2c");
        assertThat(BizCodes.commonAncestor(Arrays.asList("", null))).isEmpty();
        assertThat(BizCodes.commonAncestor(List.of())).isEmpty();
        assertThat(BizCodes.commonAncestor(List.of("self.vsmall.2c", "2b"))).isEmpty();
    }
}
