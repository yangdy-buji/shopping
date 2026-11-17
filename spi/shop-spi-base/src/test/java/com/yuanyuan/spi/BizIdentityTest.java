package com.yuanyuan.spi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class BizIdentityTest {

    @Test
    void chainGoesFromSelfToRoot() {
        assertThat(BizIdentity.of("dropship.self.vsmall.2c").chain())
                .extracting(BizIdentity::code)
                .containsExactly("dropship.self.vsmall.2c", "self.vsmall.2c", "vsmall.2c", "2c");
    }

    @Test
    void rootHasNoParent() {
        BizIdentity root = BizIdentity.of("2c");
        assertThat(root.parent()).isEmpty();
        assertThat(root.isRoot()).isTrue();
        assertThat(root.chain()).containsExactly(root);
    }

    @Test
    void parentDropsLeftmostSegment() {
        assertThat(BizIdentity.of("s1024.vsmall.2c").parent()).contains(BizIdentity.of("vsmall.2c"));
        assertThat(BizIdentity.of("vsmall.2c").isRoot()).isFalse();
        assertThat(BizIdentity.of("voucher.self.vsmall.2c").segments())
                .containsExactly("voucher", "self", "vsmall", "2c");
        assertThat(BizIdentity.of("a-b.2c")).hasToString("a-b.2c");
    }

    @Test
    void descendantCheckIsSegmentAware() {
        BizIdentity dropship = BizIdentity.of("dropship.self.vsmall.2c");
        assertThat(dropship.isSameOrDescendantOf(BizIdentity.of("vsmall.2c"))).isTrue();
        assertThat(dropship.isSameOrDescendantOf(dropship)).isTrue();
        assertThat(dropship.isSameOrDescendantOf(BizIdentity.of("ll.2c"))).isFalse();
        assertThat(BizIdentity.of("xvsmall.2c").isSameOrDescendantOf(BizIdentity.of("vsmall.2c")))
                .isFalse();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(
            strings = {
                "Vsmall.2c", // 大写
                "self..2c", // 空段
                ".2c",
                "2c.",
                "-a.2c", // 段首连字符
                "a-.2c", // 段尾连字符
                "a_b.2c",
                "a b.2c"
            })
    void rejectsInvalidCodes(String code) {
        assertThat(BizIdentity.isValid(code)).isFalse();
        assertThatThrownBy(() -> BizIdentity.of(code)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsCodesLongerThan64() {
        String ok = "a".repeat(61) + ".2c"; // 64
        assertThat(BizIdentity.of(ok).code()).hasSize(64);
        String tooLong = "a".repeat(62) + ".2c"; // 65
        assertThatThrownBy(() -> BizIdentity.of(tooLong))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("65 chars");
    }
}
