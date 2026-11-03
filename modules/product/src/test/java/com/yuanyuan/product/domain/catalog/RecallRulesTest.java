package com.yuanyuan.product.domain.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class RecallRulesTest {

    @Test
    void scopeIsDeduplicatedAndLimited() {
        assertThat(RecallRules.distinctIds(Arrays.asList(3L, null, 3L, 0L, 5L))).containsExactly(3L, 5L);
        assertThat(RecallRules.distinctIds(null)).isEmpty();
        RecallRules.requireScope(List.of(1L), List.of());
        RecallRules.requireScope(List.of(), List.of(2L));
        assertThatThrownBy(() -> RecallRules.requireScope(List.of(), List.of()))
                .isInstanceOf(BizException.class)
                .hasFieldOrPropertyWithValue("messageKey", "COMMON_INVALID_ARGUMENT.product.recallScopeRequired");
        List<Long> many = new ArrayList<>();
        for (long i = 1; i <= 201; i++) {
            many.add(i);
        }
        assertThatThrownBy(() -> RecallRules.requireScope(many, List.of())).isInstanceOf(BizException.class);
    }

    @Test
    void textFieldsAreRequiredAndBounded() {
        RecallRules.requireText("Heater recall", "Fire hazard", "Stop using it.", null, "https://www.cpsc.gov/x");
        assertThatThrownBy(() -> RecallRules.requireText(" ", "h", "n", null, null))
                .hasFieldOrPropertyWithValue("messageKey", "COMMON_INVALID_ARGUMENT.product.recallFieldsRequired");
        assertThatThrownBy(() -> RecallRules.requireText("t".repeat(201), "h", "n", null, null))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> RecallRules.requireText("t", "h", "n", "c".repeat(65), null))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> RecallRules.requireText("t", "h", "n", null, "javascript:alert(1)"))
                .hasFieldOrPropertyWithValue("messageKey", "COMMON_INVALID_ARGUMENT.product.recallNoticeUrl");
        assertThatThrownBy(() -> RecallRules.requireRemedy(null)).isInstanceOf(BizException.class);
    }

    @Test
    void recallNumberAndTrim() {
        assertThat(RecallRules.recallNo(36)).isEqualTo("RC10");
        assertThat(RecallRules.trimToNull("  ")).isNull();
        assertThat(RecallRules.trimToNull(" a ")).isEqualTo("a");
    }
}
