package com.yuanyuan.agent.application;

import com.yuanyuan.agent.api.AiOutcome;
import com.yuanyuan.agent.domain.Hashes;
import com.yuanyuan.agent.infrastructure.AgentRepository;
import com.yuanyuan.agent.infrastructure.AgentRepository.CallRow;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.ai.CompletionResult;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/** 一次调用的审计上下文（原 {@link AiModelGateway} 内部类，iteration-5 #887）。 */
final class AiCallAudit {
    private final AgentRepository repo;
    private final MeterRegistry meters;
    private final Clock clock;
    private final BizContext biz;
    private final String role;
    private final String skill;
    private final String promptCode;
    private final int promptVersion;
    private final String tier;
    private final String requestedModel;
    private final String providerCode;

    AiCallAudit(
            AgentRepository repo,
            MeterRegistry meters,
            Clock clock,
            BizContext biz,
            String role,
            String skill,
            String promptCode,
            int promptVersion,
            String tier,
            String requestedModel) {
        this(repo, meters, clock, biz, role, skill, promptCode, promptVersion, tier, requestedModel, "");
    }

    private AiCallAudit(
            AgentRepository repo,
            MeterRegistry meters,
            Clock clock,
            BizContext biz,
            String role,
            String skill,
            String promptCode,
            int promptVersion,
            String tier,
            String requestedModel,
            String providerCode) {
        this.repo = repo;
        this.meters = meters;
        this.clock = clock;
        this.biz = biz;
        this.role = role;
        this.skill = skill;
        this.promptCode = promptCode;
        this.promptVersion = promptVersion;
        this.tier = tier;
        this.requestedModel = requestedModel;
        this.providerCode = providerCode;
    }

    AiCallAudit withProvider(String code) {
        return new AiCallAudit(
                repo, meters, clock, biz, role, skill, promptCode, promptVersion, tier, requestedModel, code);
    }

    void write(
            long id,
            String inputHash,
            CompletionResult res,
            BigDecimal cost,
            AiOutcome outcome,
            String errorKind,
            long durationMs) {
        repo.insertCall(
                new CallRow(
                        id,
                        biz.identity().code(),
                        role,
                        skill,
                        promptCode,
                        promptVersion,
                        tier,
                        res == null ? requestedModel : res.model(),
                        providerCode,
                        null,
                        null,
                        inputHash.isEmpty() ? Hashes.sha256("") : inputHash,
                        res == null ? null : Hashes.sha256(res.text()),
                        res == null ? 0 : res.usage().inputTokens(),
                        res == null ? 0 : res.usage().outputTokens(),
                        res == null ? 0 : res.usage().cacheReadTokens(),
                        res == null ? 0 : res.usage().cacheWriteTokens(),
                        cost == null ? BigDecimal.ZERO : cost,
                        outcome.name(),
                        errorKind,
                        durationMs),
                now());
        meters.counter("shop.agent.ai.calls", "outcome", outcome.name(), "role", role)
                .increment();
        if (cost != null && cost.signum() > 0) {
            meters.counter("shop.agent.ai.cost.usd", "role", role).increment(cost.doubleValue());
        }
    }

    void writePending(long id, long batchId, String customId, String inputHash) {
        repo.insertCall(
                new CallRow(
                        id,
                        biz.identity().code(),
                        role,
                        skill,
                        promptCode,
                        promptVersion,
                        tier,
                        requestedModel,
                        providerCode,
                        batchId,
                        customId,
                        inputHash,
                        null,
                        0,
                        0,
                        0,
                        0,
                        BigDecimal.ZERO,
                        AiOutcome.PENDING.name(),
                        null,
                        0),
                now());
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
