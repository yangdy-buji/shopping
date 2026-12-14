package com.yuanyuan.agent.application;

import com.yuanyuan.agent.api.AgentError;
import com.yuanyuan.agent.api.AiBatchCommand;
import com.yuanyuan.agent.api.AiBatchItemResult;
import com.yuanyuan.agent.api.AiCallCommand;
import com.yuanyuan.agent.api.AiCallResult;
import com.yuanyuan.agent.api.AiCitation;
import com.yuanyuan.agent.api.AiCompletionApi;
import com.yuanyuan.agent.api.AiOutcome;
import com.yuanyuan.agent.api.AiServerTool;
import com.yuanyuan.agent.domain.AiPricing;
import com.yuanyuan.agent.domain.Hashes;
import com.yuanyuan.agent.domain.PiiGuard;
import com.yuanyuan.agent.domain.PromptTemplate;
import com.yuanyuan.agent.infrastructure.AgentRepository;
import com.yuanyuan.channel.ai.api.AiChannelApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.ai.AiCapability;
import com.yuanyuan.spi.ai.AiModelProvider;
import com.yuanyuan.spi.ai.CompletionRequest;
import com.yuanyuan.spi.ai.CompletionResult;
import com.yuanyuan.spi.ai.ServerToolUsage;
import com.yuanyuan.spi.runtime.ProviderResult;
import com.yuanyuan.spi.runtime.SpiInvoker;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 平台唯一的 AI 调用入口（平台 SPI 计划 N1 步骤 3–6，设计变更 platform-spi #504–#509）。一次同步调用依次：
 *
 * <ol>
 *   <li>开关 {@code agent.ai}：关闭即 {@code AGT_AI_DISABLED}，不发请求、不记审计；
 *   <li>提示词版本（{@link PromptRegistry}，正文哈希核对）；
 *   <li>个人信息守卫（{@link PiiGuard}）：命中记审计 {@code PII_BLOCKED} 并抛 {@code AGT_PII_IN_PROMPT}，不发请求；
 *   <li>渲染、预算预检（{@link AiBudget}，按输入字符预估）：超出记审计 {@code BUDGET_EXHAUSTED} 并抛 {@code AGT_AI_BUDGET_EXHAUSTED}，不发请求；
 *   <li>事务外经 {@link SpiInvoker} 调用 AI 契约（模型名取 sys_config 档位，系统提示要求缓存）；提供方错误记审计 {@code FAILED} 并抛
 *       {@code AGT_AI_UNAVAILABLE}；
 *   <li>按实际作答的模型与用量计价、累加预算、记审计；拒答为 {@code REFUSED}；结构化输出按 schema 校验，不合法或被截断为 {@code INVALID_OUTPUT}。
 * </ol>
 * 审计只存模型、提示词版本、输入与输出的 SHA-256、用量与花费，不存原文。
 *
 * <p>模型的提供方（变更 ao-#1）：业务身份的 AI 绑定第一个是 {@code octopus} 时经 {@link AiChannelApi}（Pandora RPC 调 Octopus），审计与批次的
 * providerCode 记 {@code octopus}；否则照旧经 SPI 调接入包（claude）。批次按提交时记下的 providerCode 轮询，切换后旧批次仍由原提供方收尾。
 *
 * <p>本类管同步调用；批量在 {@link AiBatches}，审计在 {@link AiCallAudit}，请求组装与守卫在 {@link AiRequests}，输出判定在
 * {@link AiOutputJudge}（iteration-5 #887）。
 */
@Service
class AiModelGateway implements AiCompletionApi {

    private static final Logger log = LoggerFactory.getLogger(AiModelGateway.class);

    private final AgentAiSettings settings;
    private final PromptRegistry prompts;
    private final AiBudget budget;
    private final AgentRepository repo;
    private final SpiInvoker spi;
    private final IdGenerator ids;
    private final Clock clock;
    private final MeterRegistry meters;
    private final AiChannelApi channel;
    private final AiOutputJudge judge;
    private final AiBatches batches;

    AiModelGateway(
            AgentAiSettings settings,
            PromptRegistry prompts,
            AiBudget budget,
            AgentRepository repo,
            SpiInvoker spi,
            IdGenerator ids,
            Clock clock,
            MeterRegistry meters,
            AiChannelApi channel,
            AiOutputJudge judge,
            AiBatches batches) {
        this.settings = settings;
        this.prompts = prompts;
        this.budget = budget;
        this.repo = repo;
        this.spi = spi;
        this.ids = ids;
        this.clock = clock;
        this.meters = meters;
        this.channel = channel;
        this.judge = judge;
        this.batches = batches;
    }

    /**
     * 一次同步 AI 调用：开关关闭抛 AGT_AI_DISABLED；校验技能档位与公开变量，模型按档位取 agent.ai.model.light / standard。
     * 个人信息守卫命中记审计 PII_BLOCKED 并抛 AGT_PII_IN_PROMPT；按输入字符与服务端工具次数预估花费，
     * 超预算记 BUDGET_EXHAUSTED 并抛 AGT_AI_BUDGET_EXHAUSTED。
     * 业务身份绑定 Octopus 时经 AiChannelApi 调用，否则经 SPI 调接入包；提供方出错记 FAILED 并抛 AGT_AI_UNAVAILABLE。
     * 成功后按实际模型与用量计价、累加角色预算、判定输出并写审计 agt_ai_call，返回结果、花费与引用。
     */
    @Override
    public AiCallResult complete(AiCallCommand cmd) {
        requireEnabled();
        AiRequests.requirePiiModeAllowed(cmd);
        PromptTemplate template = prompts.load(cmd.promptCode(), cmd.promptVersion());
        String model = settings.model(cmd.modelTier());
        AiCallAudit audit = newAudit(cmd, model);
        guardPii(cmd, audit);
        Prepared p = prepare(cmd, template, model, audit);
        long start = System.nanoTime();
        ProviderResult<CompletionResult> r = invoke(cmd, p.request(), p.inputHash(), audit, start);
        return finish(cmd, r, p.inputHash(), audit, start);
    }

    /** 本次调用的审计记录器（业务身份、角色、技能、提示词、档位与模型）。 */
    private AiCallAudit newAudit(AiCallCommand cmd, String model) {
        return new AiCallAudit(
                repo,
                meters,
                clock,
                cmd.biz(),
                cmd.role(),
                cmd.skill(),
                cmd.promptCode(),
                cmd.promptVersion(),
                cmd.modelTier(),
                model);
    }

    /** 个人信息守卫：变量命中时记审计 PII_BLOCKED 并抛 AGT_PII_IN_PROMPT。 */
    private void guardPii(AiCallCommand cmd, AiCallAudit audit) {
        Optional<PiiGuard.Finding> pii = AiRequests.checkPii(cmd);
        if (pii.isPresent()) {
            audit.write(
                    ids.nextId(),
                    "",
                    null,
                    null,
                    AiOutcome.PII_BLOCKED,
                    "PII:" + pii.get().kind(),
                    0);
            throw AiRequests.piiBlocked(pii.get());
        }
    }

    /** 渲染好的请求与输入摘要。 */
    private record Prepared(String inputHash, CompletionRequest request) {}

    /** 渲染提示词、按输入字符与服务端工具次数预检预算（超了记 BUDGET_EXHAUSTED 并抛错），组装补全请求。 */
    private Prepared prepare(AiCallCommand cmd, PromptTemplate template, String model, AiCallAudit audit) {
        PromptTemplate rendered = AiRequests.render(template, cmd.variables());
        String inputText = AiRequests.withHistory(rendered.fullText(), cmd.history());
        String inputHash = Hashes.sha256(inputText);
        AiPricing price = settings.pricing(model);
        BigDecimal estimate =
                price.estimateInput(inputText.length(), BigDecimal.ONE).add(serverToolEstimate(cmd.serverTools()));
        Optional<String> exceeded = budget.exceeded(cmd.role(), estimate);
        if (exceeded.isPresent()) {
            audit.write(ids.nextId(), inputHash, null, null, AiOutcome.BUDGET_EXHAUSTED, exceeded.get(), 0);
            throw new BizException(AgentError.AGT_AI_BUDGET_EXHAUSTED);
        }
        CompletionRequest request = AiRequests.request(
                        cmd.modelTier(),
                        model,
                        rendered,
                        cmd.history(),
                        cmd.schema(),
                        cmd.maxOutputTokens(),
                        cmd.effort())
                .withServerTools(AiRequests.serverTools(cmd.serverTools()));
        return new Prepared(inputHash, request);
    }

    /** 调用模型：业务身份绑定 Octopus 时经 AiChannelApi，否则经 SPI 调接入包；提供方出错记 FAILED 并抛 AGT_AI_UNAVAILABLE。 */
    private ProviderResult<CompletionResult> invoke(
            AiCallCommand cmd, CompletionRequest request, String inputHash, AiCallAudit audit, long start) {
        ProviderResult<CompletionResult> r;
        try {
            Optional<String> octopus =
                    channel.boundConnection(cmd.biz().identity().code());
            if (octopus.isPresent()) {
                r = new ProviderResult<>(
                        AiChannelApi.PROVIDER,
                        octopus.get(),
                        channel.complete(
                                octopus.get(),
                                request,
                                AiRequests.meta(
                                        cmd.biz(), cmd.role(), cmd.skill(), cmd.promptCode(), cmd.promptVersion())));
            } else {
                r = spi.provider(AiModelProvider.class, cmd.biz()).execute((p, ctx) -> {
                    if (request.usesServerTools() && !p.descriptor().declares(AiCapability.SERVER_TOOLS.name())) {
                        throw SpiException.unsupported("serverTools");
                    }
                    return p.complete(ctx, request);
                });
            }
        } catch (SpiException e) {
            audit.write(
                    ids.nextId(),
                    inputHash,
                    null,
                    null,
                    AiOutcome.FAILED,
                    e.kind().name(),
                    millis(start));
            log.warn("agent.ai call {}/{} failed: {}", cmd.role(), cmd.skill(), e.kind());
            throw new BizException(AgentError.AGT_AI_UNAVAILABLE, AgentError.AGT_AI_UNAVAILABLE.defaultMessage(), e);
        }
        return r;
    }

    /** 按实际模型与用量计价、累加角色预算、判定输出并写审计，组装返回结果。 */
    private AiCallResult finish(
            AiCallCommand cmd, ProviderResult<CompletionResult> r, String inputHash, AiCallAudit audit, long start) {
        CompletionResult res = r.value();
        BigDecimal cost = settings.pricing(res.model())
                .cost(res.usage(), BigDecimal.ONE)
                .add(serverToolCost(res.serverToolUsage()));
        budget.add(cmd.role(), cost);
        AiOutcome outcome = judge.judge(res, cmd.schema());
        long callId = ids.nextId();
        audit.withProvider(r.providerCode())
                .write(
                        callId,
                        inputHash,
                        res,
                        cost,
                        outcome,
                        outcome == AiOutcome.INVALID_OUTPUT ? res.stopReason() : null,
                        millis(start));
        return new AiCallResult(
                callId,
                outcome,
                res.model(),
                res.text(),
                res.stopReason(),
                cost,
                res.citations().stream()
                        .map(c -> new AiCitation(c.url(), c.title(), c.citedText()))
                        .toList(),
                res.serverToolUsage().webSearchRequests());
    }

    @Override
    public long submitBatch(AiBatchCommand cmd) {
        requireEnabled();
        return batches.submitBatch(cmd);
    }

    /** 见 {@link AiBatches#pollDue}。 */
    int pollDue(int limit) {
        return batches.pollDue(limit);
    }

    @Override
    public List<AiBatchItemResult> batchResults(long batchId) {
        return batches.batchResults(batchId);
    }

    private void requireEnabled() {
        if (!settings.enabled()) {
            throw new BizException(AgentError.AGT_AI_DISABLED);
        }
    }

    /** 服务端工具的预估：按次数上限 × 单价（美元 / 千次）。 */
    private BigDecimal serverToolEstimate(List<AiServerTool> tools) {
        BigDecimal total = BigDecimal.ZERO;
        for (AiServerTool t : tools) {
            BigDecimal perThousand = AiServerTool.WEB_SEARCH.equals(t.type())
                    ? settings.webSearchPricePerThousand()
                    : settings.webFetchPricePerThousand();
            total = total.add(perThousand.multiply(BigDecimal.valueOf(t.maxUses())));
        }
        return total.divide(BigDecimal.valueOf(1000), 6, java.math.RoundingMode.HALF_UP);
    }

    /** 服务端工具的实际花费（次数 × 单价 / 1000，6 位小数）。 */
    private BigDecimal serverToolCost(ServerToolUsage u) {
        if (u.webSearchRequests() == 0 && u.webFetchRequests() == 0) {
            return BigDecimal.ZERO;
        }
        return settings.webSearchPricePerThousand()
                .multiply(BigDecimal.valueOf(u.webSearchRequests()))
                .add(settings.webFetchPricePerThousand().multiply(BigDecimal.valueOf(u.webFetchRequests())))
                .divide(BigDecimal.valueOf(1000), 6, java.math.RoundingMode.HALF_UP);
    }

    private static long millis(long startNanos) {
        return Duration.ofNanos(System.nanoTime() - startNanos).toMillis();
    }
}
