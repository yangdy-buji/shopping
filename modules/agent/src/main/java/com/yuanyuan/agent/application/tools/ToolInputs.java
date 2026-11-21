package com.yuanyuan.agent.application.tools;

import com.yuanyuan.agent.api.AgentError;
import com.yuanyuan.common.BizException;
import java.util.List;
import java.util.function.Function;

/** 读工具入参的校验（不合法一律 {@link AgentError#AGT_TOOL_INVALID_INPUT}）。 */
final class ToolInputs {

    private ToolInputs() {}

    static String required(String value) {
        if (value == null || value.isBlank()) {
            throw new BizException(AgentError.AGT_TOOL_INVALID_INPUT);
        }
        return value.strip();
    }

    static <T> List<T> enums(List<String> values, Function<String, T> parse) {
        if (values == null || values.isEmpty()) {
            return null;
        }
        try {
            return values.stream().map(String::strip).map(parse).toList();
        } catch (IllegalArgumentException e) {
            throw new BizException(AgentError.AGT_TOOL_INVALID_INPUT);
        }
    }
}
