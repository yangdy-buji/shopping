package com.yuanyuan.product.api;

/** 字段级校验问题；fieldPath 如 returnPolicy.returnDays。 */
public record ValidationIssue(String fieldPath, String code, String message) {}
