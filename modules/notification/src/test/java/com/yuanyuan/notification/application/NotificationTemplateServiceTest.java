package com.yuanyuan.notification.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.notification.domain.TemplateVariables;
import org.junit.jupiter.api.Test;

/** 变量提取与渲染同一语法（完整的草稿、发布与映射流程见 app 的 AdminContentOpsIntegrationTest）。 */
class NotificationTemplateServiceTest {

    @Test
    void extractsVariablesFromSubjectAndBodyIncludingSpaces() {
        assertThat(TemplateVariables.of("Order {{orderNo}}", "Hi {{ name }}\n{{a.b}} {{orderNo}} {not} {{}}"))
                .containsExactly("a.b", "name", "orderNo");
    }

    @Test
    void nullPartsAreIgnored() {
        assertThat(TemplateVariables.of(null, "plain")).isEmpty();
    }
}
