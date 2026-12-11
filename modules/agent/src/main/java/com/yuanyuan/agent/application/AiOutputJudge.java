package com.yuanyuan.agent.application;

import com.yuanyuan.agent.api.AiOutcome;
import com.yuanyuan.agent.domain.JsonSubsetSchema;
import com.yuanyuan.spi.ai.CompletionResult;
import com.yuanyuan.spi.ai.StopReasons;
import java.util.Optional;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 模型输出判定（从 {@link AiModelGateway} 拆出，iteration-5 #887）。 */
@Component
class AiOutputJudge {

    private final JsonMapper json = JsonMapper.builder().build();

    /** 拒答 → REFUSED；被截断 → INVALID_OUTPUT；有 schema 时不是合法 JSON 或不符合 → INVALID_OUTPUT。 */
    AiOutcome judge(CompletionResult res, Optional<String> schema) {
        if (res.refused()) {
            return AiOutcome.REFUSED;
        }
        if (StopReasons.MAX_TOKENS.equals(res.stopReason())) {
            return AiOutcome.INVALID_OUTPUT;
        }
        if (schema.isEmpty()) {
            return AiOutcome.OK;
        }
        try {
            JsonNode s = json.readTree(schema.get());
            JsonNode v = json.readTree(res.text());
            return JsonSubsetSchema.validate(s, v).isEmpty() ? AiOutcome.OK : AiOutcome.INVALID_OUTPUT;
        } catch (JacksonException e) {
            return AiOutcome.INVALID_OUTPUT;
        }
    }
}
