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

    /** 回归：变量值里的字面量 \n（如商品标题）原样输出，只有模板本身的 \n 转换为换行。 */
    @Test
    void variableValuesAreNotNewlineConverted() {
        assertThat(TemplateRenderer.render("Item: {{title}}", Map.of("title", "Cable 3ft \\n Pro")))
                .isEqualTo("Item: Cable 3ft \\n Pro");
    }

    @Test
    void brandIsAGlobalVariableDefaultingToTheSiteBrand() {
        assertThat(TemplateRenderer.render("Welcome to {{brand}}", Map.of())).isEqualTo("Welcome to VS Goods");
        assertThat(TemplateRenderer.render("Welcome to {{ brand }}", Map.of("brand", "Acme")))
                .isEqualTo("Welcome to Acme");
    }
}
