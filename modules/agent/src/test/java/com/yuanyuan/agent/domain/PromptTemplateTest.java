package com.yuanyuan.agent.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.junit.jupiter.api.Test;

class PromptTemplateTest {

    @Test
    void splitsSystemAndUserAndRenders() {
        PromptTemplate t =
                PromptTemplate.parse("You are {{role}}.\n=== user ===\nOrder {{ orderNo }} is {{status}}.\n");
        assertThat(t.system()).isEqualTo("You are {{role}}.");
        assertThat(t.variables()).containsExactly("role", "orderNo", "status");
        PromptTemplate r = t.render(Map.of("role", "a clerk", "orderNo", "1001", "status", "$5 \\ late"));
        assertThat(r.system()).isEqualTo("You are a clerk.");
        assertThat(r.user()).isEqualTo("Order 1001 is $5 \\ late.");
        assertThat(r.fullText()).isEqualTo("You are a clerk.\n=== user ===\nOrder 1001 is $5 \\ late.");
    }

    @Test
    void withoutMarkerEverythingIsTheUserMessage() {
        PromptTemplate t = PromptTemplate.parse("Just {{x}}");
        assertThat(t.system()).isEmpty();
        assertThat(t.user()).isEqualTo("Just {{x}}");
        assertThat(PromptTemplate.parse("=== user ===\nhi").user()).isEqualTo("hi");
    }

    @Test
    void missingVariableIsRejected() {
        assertThatThrownBy(() -> PromptTemplate.parse("{{a}} {{b}}").render(Map.of("a", "1")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("missing prompt variable b");
    }
}
