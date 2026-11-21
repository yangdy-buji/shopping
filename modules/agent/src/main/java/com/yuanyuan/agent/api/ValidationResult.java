package com.yuanyuan.agent.api;

import java.util.List;

/**
 * 动作输入的规则校验结果（AI 自动化页「护栏 → 双重校验」：数字由代码重算，引用的对象必须能查到）。
 *
 * @param errors 不通过的原因码（如 {@code title.blank}、{@code product.notFound}），通过时为空
 */
public record ValidationResult(List<String> errors) {

    public ValidationResult {
        errors = errors == null ? List.of() : List.copyOf(errors);
    }

    public static ValidationResult ok() {
        return new ValidationResult(List.of());
    }

    public static ValidationResult fail(String... errors) {
        return new ValidationResult(List.of(errors));
    }

    public boolean valid() {
        return errors.isEmpty();
    }
}
