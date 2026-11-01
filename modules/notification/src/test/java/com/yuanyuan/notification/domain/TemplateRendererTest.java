package com.yuanyuan.notification.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

class TemplateRendererTest {
    @Test
    void replacesVariablesAndNewlines() {
        assertThat(TemplateRenderer.render(
                        "Code {{code}}.\\nBye {{ name }}{{missing}}", Map.of("code", "123456", "name", "$Ann\\")))
                .isEqualTo("Code 123456.\nBye $Ann\\");
        assertThat(TemplateRenderer.render(null, Map.of())).isEmpty();
    }
}
