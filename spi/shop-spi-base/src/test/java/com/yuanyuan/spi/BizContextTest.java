package com.yuanyuan.spi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class BizContextTest {

    @Test
    void identityIsRequired() {
        assertThatThrownBy(() -> new BizContext(null, Set.of(), null, null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void scenesAreCopiedAndAccumulated() {
        Set<String> mutable = new HashSet<>(Set.of("fulfillment:CREDENTIAL"));
        BizContext ctx = new BizContext(BizIdentity.of("credential.self.vsmall.2c"), mutable, null, null);
        mutable.add("gift");
        assertThat(ctx.scenes()).containsExactly("fulfillment:CREDENTIAL");

        BizContext next = ctx.withScene("gift").withDocumentNo("O1001").withTraceId("t-1");
        assertThat(next.hasScene("gift")).isTrue();
        assertThat(next.hasScene("fulfillment:CREDENTIAL")).isTrue();
        assertThat(next.document()).contains("O1001");
        assertThat(next.trace()).contains("t-1");
        assertThat(ctx.hasScene("gift")).isFalse();
    }

    @Test
    void factoriesStartEmpty() {
        BizContext ctx = BizContext.of("self.vsmall.2c");
        assertThat(ctx.identity()).isEqualTo(BizIdentity.of("self.vsmall.2c"));
        assertThat(ctx.scenes()).isEmpty();
        assertThat(ctx.document()).isEmpty();
        assertThat(ctx.trace()).isEmpty();
        assertThat(new BizContext(BizIdentity.of("2c"), null, null, null).scenes())
                .isEmpty();
    }
}
