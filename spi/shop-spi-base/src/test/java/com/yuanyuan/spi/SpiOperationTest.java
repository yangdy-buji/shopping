package com.yuanyuan.spi;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SpiOperationTest {

    interface Port {
        @SpiOperation(breaker = true, breakerGroup = "address", timeoutMs = 3000)
        String verify(String address);

        String query(String id);
    }

    @Test
    void declaresBreakerAndTimeoutPerMethod() throws Exception {
        SpiOperation op = Port.class.getMethod("verify", String.class).getAnnotation(SpiOperation.class);
        assertThat(op.breaker()).isTrue();
        assertThat(op.breakerGroup()).isEqualTo("address");
        assertThat(op.timeoutMs()).isEqualTo(3000);
        assertThat(Port.class.getMethod("query", String.class).getAnnotation(SpiOperation.class))
                .isNull();
    }

    @Test
    void defaultsAreNoBreakerAndContractTimeout() throws Exception {
        SpiOperation onMethod = Holder.class.getMethod("call").getAnnotation(SpiOperation.class);
        assertThat(onMethod.breaker()).isFalse();
        assertThat(onMethod.breakerGroup()).isEmpty();
        assertThat(onMethod.timeoutMs()).isZero();
    }

    interface Holder {
        @SpiOperation
        void call();
    }
}
