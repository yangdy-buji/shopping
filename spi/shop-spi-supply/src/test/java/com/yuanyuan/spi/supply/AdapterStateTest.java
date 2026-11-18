package com.yuanyuan.spi.supply;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.spi.SpiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AdapterStateTest {

    @Test
    void acceptsJsonObjectsUpTo4KbOfUtf8() {
        String filler = "x".repeat(AdapterState.MAX_BYTES - "{\"a\":\"\"}".length());
        assertThat(AdapterState.of("{\"a\":\"" + filler + "\"}").json()).hasSize(AdapterState.MAX_BYTES);
        assertThat(AdapterState.EMPTY.isEmpty()).isTrue();
        assertThat(AdapterState.of(" { } ").isEmpty()).isTrue();
        assertThat(AdapterState.of("{\"stage\":\"CART\",\"n\":[1,2.5e3,-0.1,true,null,{\"k\":\"\\u00e9\\n\"}]}")
                        .isEmpty())
                .isFalse();
    }

    @Test
    void rejectsStatesOver4KbCountingUtf8Bytes() {
        String chinese = "货".repeat(1400); // 3 bytes each: 4200 bytes > 4096, but only 1400 chars
        assertThatThrownBy(() -> AdapterState.of("{\"a\":\"" + chinese + "\"}"))
                .isInstanceOfSatisfying(SpiException.class, e -> {
                    assertThat(e.kind()).isEqualTo(SpiException.Kind.INVALID_REQUEST);
                    assertThat(e.reasonCode()).contains(SupplyReasons.ADAPTER_STATE_TOO_LARGE);
                });
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "null",
                "[]",
                "\"s\"",
                "{",
                "{\"a\":}",
                "{\"a\":1,}",
                "{a:1}",
                "{\"a\":01}",
                "{} {}",
                "{\"a\":\"\t\"}"
            })
    void rejectsAnythingButAJsonObject(String json) {
        assertThatThrownBy(() -> AdapterState.of(json))
                .isInstanceOfSatisfying(
                        SpiException.class,
                        e -> assertThat(e.reasonCode()).contains(SupplyReasons.ADAPTER_STATE_INVALID));
    }

    @Test
    void toStringHidesTheContent() {
        assertThat(AdapterState.of("{\"orderId\":\"CJ123\"}").toString()).doesNotContain("CJ123");
    }
}
