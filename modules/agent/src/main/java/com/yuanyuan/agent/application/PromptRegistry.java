package com.yuanyuan.agent.application;

import com.yuanyuan.agent.api.AgentError;
import com.yuanyuan.agent.domain.Hashes;
import com.yuanyuan.agent.domain.PromptTemplate;
import com.yuanyuan.agent.infrastructure.AgentRepository;
import com.yuanyuan.common.BizException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 提示词版本（AI 自动化页「护栏 → 审计」：提示词在代码仓库里管理，改动走评审）：正文在 classpath {@code prompts/<code>/v<n>.md}，agt_prompt 登记
 * 版本与正文 SHA-256。未登记、已停用、文件缺失或正文与登记的哈希不一致（改了正文却没升版本）都拒绝调用（{@code AGT_PROMPT_NOT_FOUND}）。
 */
@Component
class PromptRegistry {

    private static final Logger log = LoggerFactory.getLogger(PromptRegistry.class);

    private final AgentRepository repo;

    PromptRegistry(AgentRepository repo) {
        this.repo = repo;
    }

    PromptTemplate load(String code, int version) {
        AgentRepository.PromptRow row = repo.prompt(code, version)
                .filter(r -> "ACTIVE".equals(r.status()))
                .orElseThrow(() -> new BizException(AgentError.AGT_PROMPT_NOT_FOUND));
        String path = "prompts/" + code + "/v" + version + ".md";
        byte[] bytes;
        try (InputStream in = PromptRegistry.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) {
                log.error("prompt file {} is registered but missing", path);
                throw new BizException(AgentError.AGT_PROMPT_NOT_FOUND);
            }
            bytes = in.readAllBytes();
        } catch (IOException e) {
            throw new BizException(AgentError.AGT_PROMPT_NOT_FOUND);
        }
        if (!Hashes.sha256(bytes).equals(row.contentSha256())) {
            log.error("prompt file {} does not match its registered hash; register a new version", path);
            throw new BizException(AgentError.AGT_PROMPT_NOT_FOUND);
        }
        return PromptTemplate.parse(new String(bytes, StandardCharsets.UTF_8));
    }
}
