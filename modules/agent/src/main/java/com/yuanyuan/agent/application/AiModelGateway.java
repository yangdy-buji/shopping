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
import com.yuanyuan.agent.api.AiTurn;
import com.yuanyuan.agent.api.PiiMode;
import com.yuanyuan.agent.domain.AiPricing;
import com.yuanyuan.agent.domain.ConversationSkill;
import com.yuanyuan.agent.domain.Hashes;
import com.yuanyuan.agent.domain.JsonSubsetSchema;
import com.yuanyuan.agent.domain.PiiGuard;
import com.yuanyuan.agent.domain.PromptTemplate;
import com.yuanyuan.agent.infrastructure.AgentRepository;
import com.yuanyuan.agent.infrastructure.AgentRepository.BatchRow;
import com.yuanyuan.agent.infrastructure.AgentRepository.CallRow;
import com.yuanyuan.channel.ai.api.AiChannelApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.events.agent.AiBatchCompleted;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.ai.AiCapability;
import com.yuanyuan.spi.ai.AiModelProvider;
import com.yuanyuan.spi.ai.BatchItem;
import com.yuanyuan.spi.ai.BatchItemResult;
import com.yuanyuan.spi.ai.BatchStatus;
import com.yuanyuan.spi.ai.CompletionRequest;
import com.yuanyuan.spi.ai.CompletionResult;
import com.yuanyuan.spi.ai.Message;
import com.yuanyuan.spi.ai.ModelTier;
import com.yuanyuan.spi.ai.ServerTool;
import com.yuanyuan.spi.ai.ServerToolUsage;
import com.yuanyuan.spi.ai.StopReasons;
import com.yuanyuan.spi.runtime.ProviderResult;
import com.yuanyuan.spi.runtime.SpiInvoker;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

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
 */
@Service
class AiModelGateway implements AiCompletionApi {

    private static final Logger log = LoggerFactory.getLogger(AiModelGateway.class);

    static final Duration FIRST_POLL = Duration.ofMinutes(1);
    static final Duration POLL_INTERVAL = Duration.ofMinutes(5);

    private final AgentAiSettings settings;
    private final PromptRegistry prompts;
    private final AiBudget budget;
    private final AgentRepository repo;
    private final SpiInvoker spi;
    private final IdGenerator ids;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final ApplicationEventPublisher events;
    private final MeterRegistry meters;
    private final AiChannelApi channel;
    private final JsonMapper json = JsonMapper.builder().build();

    AiModelGateway(
            AgentAiSettings settings,
            PromptRegistry prompts,
            AiBudget budget,
            AgentRepository repo,
            SpiInvoker spi,
            IdGenerator ids,
            Clock clock,
            TransactionTemplate tx,
            ApplicationEventPublisher events,
            MeterRegistry meters,
            AiChannelApi channel) {
        this.settings = settings;
        this.prompts = prompts;
        this.budget = budget;
        this.repo = repo;
        this.spi = spi;
        this.ids = ids;
        this.clock = clock;
        this.tx = tx;
        this.events = events;
        this.meters = meters;
        this.channel = channel;
    }

    // ---------------------------------------------------------------- 同步调用

    @Override
    public AiCallResult complete(AiCallCommand cmd) {
        requireEnabled();
        requirePiiModeAllowed(cmd);
        PromptTemplate template = prompts.load(cmd.promptCode(), cmd.promptVersion());
        String model = settings.model(cmd.modelTier());
        Audit audit = new Audit(
                cmd.biz(), cmd.role(), cmd.skill(), cmd.promptCode(), cmd.promptVersion(), cmd.modelTier(), model);
        Optional<PiiGuard.Finding> pii = checkPii(cmd);
        if (pii.isPresent()) {
            audit.write(
                    ids.nextId(),
                    "",
                    null,
                    null,
                    AiOutcome.PII_BLOCKED,
                    "PII:" + pii.get().kind(),
                    0);
            throw piiBlocked(pii.get());
        }
        PromptTemplate rendered = render(template, cmd.variables());
        String inputText = withHistory(rendered.fullText(), cmd.history());
        String inputHash = Hashes.sha256(inputText);
        AiPricing price = settings.pricing(model);
        BigDecimal estimate =
                price.estimateInput(inputText.length(), BigDecimal.ONE).add(serverToolEstimate(cmd.serverTools()));
        Optional<String> exceeded = budget.exceeded(cmd.role(), estimate);
        if (exceeded.isPresent()) {
            audit.write(ids.nextId(), inputHash, null, null, AiOutcome.BUDGET_EXHAUSTED, exceeded.get(), 0);
            throw new BizException(AgentError.AGT_AI_BUDGET_EXHAUSTED);
        }
        CompletionRequest request = request(
                        cmd.modelTier(),
                        model,
                        rendered,
                        cmd.history(),
                        cmd.schema(),
                        cmd.maxOutputTokens(),
                        cmd.effort())
                .withServerTools(serverTools(cmd.serverTools()));
        long start = System.nanoTime();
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
                                meta(cmd.biz(), cmd.role(), cmd.skill(), cmd.promptCode(), cmd.promptVersion())));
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
        CompletionResult res = r.value();
        BigDecimal cost = settings.pricing(res.model())
                .cost(res.usage(), BigDecimal.ONE)
                .add(serverToolCost(res.serverToolUsage()));
        budget.add(cmd.role(), cost);
        AiOutcome outcome = judge(res, cmd.schema());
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

    // ---------------------------------------------------------------- 批量

    @Override
    public long submitBatch(AiBatchCommand cmd) {
        requireEnabled();
        PromptTemplate template = prompts.load(cmd.promptCode(), cmd.promptVersion());
        String model = settings.model(cmd.modelTier());
        Audit audit = new Audit(
                cmd.biz(), cmd.role(), cmd.skill(), cmd.promptCode(), cmd.promptVersion(), cmd.modelTier(), model);
        for (AiBatchCommand.Item item : cmd.items()) {
            Optional<PiiGuard.Finding> pii = PiiGuard.check(item.variables());
            if (pii.isPresent()) {
                audit.write(
                        ids.nextId(),
                        "",
                        null,
                        null,
                        AiOutcome.PII_BLOCKED,
                        "PII:" + pii.get().kind(),
                        0);
                throw piiBlocked(pii.get());
            }
        }
        BigDecimal discount = settings.batchDiscount();
        AiPricing price = settings.pricing(model);
        List<BatchItem> items = new ArrayList<>();
        Map<String, String> inputHashes = new HashMap<>();
        BigDecimal estimate = BigDecimal.ZERO;
        for (AiBatchCommand.Item item : cmd.items()) {
            PromptTemplate rendered = render(template, item.variables());
            inputHashes.put(item.customId(), Hashes.sha256(rendered.fullText()));
            estimate = estimate.add(price.estimateInput(rendered.fullText().length(), discount));
            items.add(new BatchItem(
                    item.customId(),
                    request(
                            cmd.modelTier(),
                            model,
                            rendered,
                            List.of(),
                            cmd.schema(),
                            cmd.maxOutputTokens(),
                            cmd.effort())));
        }
        Optional<String> exceeded = budget.exceeded(cmd.role(), estimate);
        if (exceeded.isPresent()) {
            audit.write(ids.nextId(), "", null, null, AiOutcome.BUDGET_EXHAUSTED, exceeded.get(), 0);
            throw new BizException(AgentError.AGT_AI_BUDGET_EXHAUSTED);
        }
        ProviderResult<String> r;
        try {
            Optional<String> octopus =
                    channel.boundConnection(cmd.biz().identity().code());
            if (octopus.isPresent()) {
                r = new ProviderResult<>(
                        AiChannelApi.PROVIDER,
                        octopus.get(),
                        channel.submitBatch(
                                octopus.get(),
                                items,
                                meta(cmd.biz(), cmd.role(), cmd.skill(), cmd.promptCode(), cmd.promptVersion())));
            } else {
                r = spi.provider(AiModelProvider.class, cmd.biz())
                        .execute((p, ctx) -> p.batches()
                                .orElseThrow(() -> SpiException.unsupported("batches"))
                                .submit(ctx, items));
            }
        } catch (SpiException e) {
            audit.write(ids.nextId(), "", null, null, AiOutcome.FAILED, e.kind().name(), 0);
            throw new BizException(AgentError.AGT_AI_UNAVAILABLE, AgentError.AGT_AI_UNAVAILABLE.defaultMessage(), e);
        }
        long batchId = ids.nextId();
        LocalDateTime now = now();
        Audit itemAudit = audit.withProvider(r.providerCode());
        tx.executeWithoutResult(s -> {
            repo.insertBatch(
                    new BatchRow(
                            batchId,
                            r.providerCode(),
                            r.connectionId(),
                            r.value(),
                            cmd.biz().identity().code(),
                            cmd.role(),
                            cmd.skill(),
                            cmd.purpose(),
                            items.size(),
                            cmd.schema().orElse(null),
                            "IN_PROGRESS",
                            0,
                            0),
                    now.plus(FIRST_POLL),
                    now);
            for (BatchItem item : items) {
                itemAudit.writePending(ids.nextId(), batchId, item.customId(), inputHashes.get(item.customId()));
            }
        });
        log.info(
                "agent.ai batch {} submitted: provider={} items={} purpose={}",
                batchId,
                r.providerCode(),
                items.size(),
                cmd.purpose());
        return batchId;
    }

    /** 轮询到期的批次（任务 {@code agent.ai-batch-poll}）；返回本轮结束的批次数。 */
    int pollDue(int limit) {
        int ended = 0;
        for (BatchRow b : repo.dueBatches(now(), limit)) {
            try {
                if (poll(b)) {
                    ended++;
                }
            } catch (RuntimeException e) {
                log.warn(
                        "agent.ai batch {} poll failed: {}",
                        b.id(),
                        e instanceof SpiException s ? s.kind() : e.getClass().getSimpleName());
                repo.reschedule(b.id(), b.version(), now().plus(POLL_INTERVAL), now());
            }
        }
        return ended;
    }

    boolean poll(BatchRow b) {
        BatchStatus status = viaOctopus(b)
                ? channel.pollBatch(b.connectionId(), b.providerBatchId())
                : providerCall(b)
                        .call((p, ctx) -> p.batches()
                                .orElseThrow(() -> SpiException.unsupported("batches"))
                                .poll(ctx, b.providerBatchId()));
        if (!status.ended()) {
            repo.reschedule(b.id(), b.version(), now().plus(POLL_INTERVAL), now());
            return false;
        }
        List<BatchItemResult> results = fetchResults(b);
        Optional<String> schema = Optional.ofNullable(b.outputSchema());
        BigDecimal discount = settings.batchDiscount();
        int succeeded = 0;
        int failed = 0;
        List<Runnable> writes = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        LocalDateTime now = now();
        for (BatchItemResult item : results) {
            if (item.result().isPresent()) {
                succeeded++;
                CompletionResult res = item.result().get();
                BigDecimal cost = settings.pricing(res.model()).cost(res.usage(), discount);
                total = total.add(cost);
                AiOutcome outcome = judge(res, schema);
                writes.add(() -> repo.finishBatchItem(
                        b.id(),
                        item.customId(),
                        res.model(),
                        Hashes.sha256(res.text()),
                        res.usage().inputTokens(),
                        res.usage().outputTokens(),
                        res.usage().cacheReadTokens(),
                        res.usage().cacheWriteTokens(),
                        cost,
                        outcome.name(),
                        null,
                        now));
            } else {
                failed++;
                writes.add(() -> repo.finishBatchItem(
                        b.id(),
                        item.customId(),
                        "",
                        null,
                        0,
                        0,
                        0,
                        0,
                        BigDecimal.ZERO,
                        AiOutcome.FAILED.name(),
                        (item.outcome() + " " + item.errorType()).strip(),
                        now));
            }
        }
        int ok = succeeded;
        int ko = failed;
        BigDecimal cost = total;
        Boolean done = tx.execute(s -> {
            if (repo.markEnded(b.id(), b.version(), ok, ko, 0, 0, now) != 1) {
                return false;
            }
            writes.forEach(Runnable::run);
            events.publishEvent(new AiBatchCompleted(
                    UUID.randomUUID().toString(),
                    String.valueOf(b.id()),
                    clock.instant(),
                    b.purpose(),
                    b.skill(),
                    ok,
                    ko,
                    b.bizCode()));
            return true;
        });
        if (Boolean.TRUE.equals(done)) {
            budget.add(b.role(), cost);
            meters.counter("shop.agent.ai.cost.usd", "role", b.role()).increment(cost.doubleValue());
            log.info("agent.ai batch {} ended: succeeded={} failed={} cost={}", b.id(), ok, ko, cost);
        }
        return Boolean.TRUE.equals(done);
    }

    @Override
    public List<AiBatchItemResult> batchResults(long batchId) {
        BatchRow b = repo.batch(batchId).orElseThrow(() -> new BizException(AgentError.AGT_AI_BATCH_NOT_FOUND));
        if (!"ENDED".equals(b.status())) {
            throw new BizException(AgentError.AGT_AI_BATCH_NOT_ENDED);
        }
        Map<String, AgentRepository.BatchItemCall> calls = new HashMap<>();
        repo.batchItemCalls(batchId).forEach(c -> calls.put(c.customId(), c));
        List<BatchItemResult> results;
        try {
            results = fetchResults(b);
        } catch (SpiException e) {
            throw new BizException(AgentError.AGT_AI_UNAVAILABLE, AgentError.AGT_AI_UNAVAILABLE.defaultMessage(), e);
        }
        List<AiBatchItemResult> out = new ArrayList<>();
        for (BatchItemResult item : results) {
            AgentRepository.BatchItemCall call = calls.get(item.customId());
            if (call == null) {
                continue;
            }
            AiOutcome outcome = AiOutcome.valueOf(call.outcome());
            out.add(new AiBatchItemResult(
                    item.customId(),
                    call.id(),
                    outcome,
                    item.result().map(CompletionResult::model).orElse(""),
                    item.result().map(CompletionResult::text).orElse("")));
        }
        return out;
    }

    // ---------------------------------------------------------------- 工具

    private static boolean viaOctopus(BatchRow b) {
        return AiChannelApi.PROVIDER.equals(b.providerCode());
    }

    private List<BatchItemResult> fetchResults(BatchRow b) {
        if (viaOctopus(b)) {
            return channel.batchResults(b.connectionId(), b.providerBatchId());
        }
        return providerCall(b)
                .call((p, ctx) -> p.batches()
                        .orElseThrow(() -> SpiException.unsupported("batches"))
                        .results(ctx, b.providerBatchId()));
    }

    /** 给 Octopus 的统计信息：业务身份、角色、技能与提示词编码@版本（不含正文与变量）。 */
    private static AiChannelApi.CallMeta meta(
            BizContext biz, String role, String skill, String promptCode, int version) {
        return new AiChannelApi.CallMeta(biz.identity().code(), role, skill, promptCode + "@" + version);
    }

    private com.yuanyuan.spi.runtime.ProviderCall<AiModelProvider> providerCall(BatchRow b) {
        return spi.provider(AiModelProvider.class, BizContext.of(b.bizCode()))
                .byCode(b.providerCode())
                .connection(b.connectionId());
    }

    private void requireEnabled() {
        if (!settings.enabled()) {
            throw new BizException(AgentError.AGT_AI_DISABLED);
        }
    }

    private static BizException piiBlocked(PiiGuard.Finding f) {
        return new BizException(
                AgentError.AGT_PII_IN_PROMPT,
                AgentError.AGT_PII_IN_PROMPT.defaultMessage(),
                Map.of("variable", f.variable(), "kind", f.kind().name()));
    }

    private static PromptTemplate render(PromptTemplate template, Map<String, String> variables) {
        try {
            return template.render(variables);
        } catch (IllegalArgumentException e) {
            throw new BizException(AgentError.AGT_PROMPT_VARIABLE_MISSING);
        }
    }

    /**
     * 个人信息模式与公开变量只对 {@link ConversationSkill} 登记的技能 + 角色开放（b2b-#21）；公开变量还要在该技能的名单里。
     * 批量调用没有这两个入参，一律 STRICT；对话历史同理只有同步调用支持。
     */
    private static void requirePiiModeAllowed(AiCallCommand cmd) {
        // 登记的聊天技能档位固定（回复 / 总结 STANDARD，翻译 LIGHT）；不符是编码错误，不是模式越权
        ConversationSkill.byCode(cmd.skill()).ifPresent(cs -> {
            if (!cs.tier().equals(cmd.modelTier())) {
                throw new IllegalArgumentException(
                        "skill " + cs.code() + " must use model tier " + cs.tier() + ", got " + cmd.modelTier());
            }
        });
        if (cmd.piiMode() == PiiMode.STRICT && cmd.publicVariables().isEmpty()) {
            return;
        }
        Optional<ConversationSkill> allowed = ConversationSkill.find(cmd.skill(), cmd.role());
        if (allowed.isEmpty() || !allowed.get().allowedPublicVariables().containsAll(cmd.publicVariables())) {
            throw new BizException(
                    AgentError.AGT_PII_MODE_NOT_ALLOWED,
                    AgentError.AGT_PII_MODE_NOT_ALLOWED.defaultMessage(),
                    Map.of("skill", cmd.skill(), "role", cmd.role()));
        }
    }

    /** 变量与历史按同一模式检查；历史命中报「history.<序号>」。 */
    private static Optional<PiiGuard.Finding> checkPii(AiCallCommand cmd) {
        Optional<PiiGuard.Finding> f = PiiGuard.check(cmd.variables(), cmd.piiMode(), cmd.publicVariables());
        if (f.isPresent()) {
            return f;
        }
        for (int i = 0; i < cmd.history().size(); i++) {
            String key = "history." + i;
            Optional<PiiGuard.Finding> h =
                    PiiGuard.check(Map.of(key, cmd.history().get(i).text()), cmd.piiMode(), Set.of());
            if (h.isPresent()) {
                return h;
            }
        }
        return Optional.empty();
    }

    /** 输入哈希与预算估算用的全文：无历史时与原来完全一致，有历史时把各轮按顺序接在后面。 */
    private static String withHistory(String fullText, List<AiTurn> history) {
        if (history.isEmpty()) {
            return fullText;
        }
        // 每轮带长度前缀，轮次边界不会因正文里的换行而混淆
        StringBuilder sb = new StringBuilder(fullText).append("\n=== history ===");
        for (AiTurn t : history) {
            sb.append('\n')
                    .append(t.role())
                    .append(':')
                    .append(t.text().length())
                    .append(':')
                    .append(t.text());
        }
        return sb.toString();
    }

    private static CompletionRequest request(
            String tier,
            String model,
            PromptTemplate rendered,
            List<AiTurn> history,
            Optional<String> schema,
            int maxTokens,
            String effort) {
        List<Message> messages = new ArrayList<>();
        for (AiTurn t : history) {
            messages.add(new Message(Message.Role.valueOf(t.role().name()), t.text()));
        }
        messages.add(Message.user(rendered.user()));
        return new CompletionRequest(
                ModelTier.valueOf(tier),
                Optional.of(model),
                rendered.system(),
                !rendered.system().isEmpty(),
                messages,
                schema,
                maxTokens,
                effort);
    }

    private static List<ServerTool> serverTools(List<AiServerTool> tools) {
        return tools.stream()
                .map(t -> new ServerTool(ServerTool.Type.valueOf(t.type()), t.maxUses(), t.allowedDomains()))
                .toList();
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

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private static long millis(long startNanos) {
        return Duration.ofNanos(System.nanoTime() - startNanos).toMillis();
    }

    /** 一次调用的审计上下文。 */
    private final class Audit {
        private final BizContext biz;
        private final String role;
        private final String skill;
        private final String promptCode;
        private final int promptVersion;
        private final String tier;
        private final String requestedModel;
        private final String providerCode;

        Audit(
                BizContext biz,
                String role,
                String skill,
                String promptCode,
                int promptVersion,
                String tier,
                String requestedModel) {
            this(biz, role, skill, promptCode, promptVersion, tier, requestedModel, "");
        }

        private Audit(
                BizContext biz,
                String role,
                String skill,
                String promptCode,
                int promptVersion,
                String tier,
                String requestedModel,
                String providerCode) {
            this.biz = biz;
            this.role = role;
            this.skill = skill;
            this.promptCode = promptCode;
            this.promptVersion = promptVersion;
            this.tier = tier;
            this.requestedModel = requestedModel;
            this.providerCode = providerCode;
        }

        Audit withProvider(String code) {
            return new Audit(biz, role, skill, promptCode, promptVersion, tier, requestedModel, code);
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
    }
}
