package com.yuanyuan.common.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.Map;

/**
 * 统一错误体（与 RFC 9457 Problem Details 兼容；“API 与鉴权规范”§3）。不得含堆栈、SQL 或个人信息。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ErrorBody(String code, String message, Map<String, Object> details, String traceId) {}
