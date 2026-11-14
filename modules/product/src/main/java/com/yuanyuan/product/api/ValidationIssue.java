package com.yuanyuan.product.api;

/** 字段级校验问题；fieldPath 如 returnPolicy.returnDays。 */
public record ValidationIssue(
        String fieldPath,
        String code,
        String message,
        @com.fasterxml.jackson.annotation.JsonIgnore String messageKey,
        @com.fasterxml.jackson.annotation.JsonIgnore java.util.List<String> args) {

    /** @param messageKey 文案资源 key，管理后台按请求语言解析；为空时只有英文 message（变更 iteration-5 #779） */
    public ValidationIssue {
        args = args == null ? java.util.List.of() : java.util.List.copyOf(args);
    }

    public ValidationIssue(String fieldPath, String code, String message) {
        this(fieldPath, code, message, null, java.util.List.of());
    }
}
