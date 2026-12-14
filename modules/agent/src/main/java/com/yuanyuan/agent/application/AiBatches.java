package com.yuanyuan.agent.application;

import com.yuanyuan.agent.api.AgentError;
import com.yuanyuan.agent.api.AiBatchCommand;
import com.yuanyuan.agent.api.AiBatchItemResult;
import com.yuanyuan.agent.api.AiOutcome;
import com.yuanyuan.agent.domain.AiPricing;
import com.yuanyuan.agent.domain.Hashes;
import com.yuanyuan.agent.domain.PiiGuard;
import com.yuanyuan.agent.domain.PromptTemplate;
import com.yuanyuan.agent.infrastructure.AgentRepository;
import com.yuanyuan.agent.infrastructure.AgentRepository.BatchRow;
import com.yuanyuan.channel.ai.api.AiChannelApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.events.agent.AiBatchCompleted;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.ai.AiModelProvider;
import com.yuanyuan.spi.ai.BatchItem;
import com.yuanyuan.spi.ai.BatchItemResult;
import com.yuanyuan.spi.ai.BatchStatus;
import com.yuanyuan.spi.ai.CompletionResult;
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
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** 批量调用：提交、轮询到期批次、取结果（从 {@link AiModelGateway} 拆出，iteration-5 #887）。批次按提交时记下的 providerCode 轮询。 */
@Component
class AiBatches {

    private static final Logger log = LoggerFactory.getLogger(AiBatches.class);

    static final Duration FIRST_POLL = Duration.ofMinutes(1);
    static final Duration POLL_INTERVAL = Duration.ofMinutes(5);
    /** 已落库、尚未拿到提供方批次 id（调提供方前预留）。 */
    static final String STATUS_SUBMITTING = "SUBMITTING";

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
    private final AiOutputJudge judge;

    AiBatches(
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
            AiChannelApi channel,
            AiOutputJudge judge) {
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
        this.judge = judge;
    }

    /**
     * 提交一批 AI 调用：任一条变量命中个人信息守卫记审计 PII_BLOCKED 并抛 AGT_PII_IN_PROMPT；按 agent.ai.batch-discount 折扣预估全部输入花费，
     * 超预算记 BUDGET_EXHAUSTED 并抛 AGT_AI_BUDGET_EXHAUSTED。
     * 业务身份绑定 Octopus 时经 AiChannelApi 提交，否则经 SPI 接入包的批量能力；提供方出错记 FAILED 并抛 AGT_AI_UNAVAILABLE。
     * 调提供方之前先落批次 agt_ai_batch（SUBMITTING，全局 review 2026-12-13 M3，iteration-5 #1005）：提交失败置 FAILED；
     * 成功后在一个事务里把批次改为 IN_PROGRESS（记下 providerCode、连接与提供方批次 id，1 分钟后首次轮询）并写每条的待定审计，返回批次 id。
     * 回写失败时行停在 SUBMITTING、日志带提供方批次 id，不会留下库里查不到的提供方批次。
     */
    long submitBatch(AiBatchCommand cmd) {
        PromptTemplate template = prompts.load(cmd.promptCode(), cmd.promptVersion());
        String model = settings.model(cmd.modelTier());
        AiCallAudit audit = newAudit(cmd, model);
        guardPii(cmd, audit);
        PreparedBatch p = prepare(cmd, template, model, audit);
        long batchId = reserveBatch(cmd, p);
        ProviderResult<String> r;
        try {
            r = invoke(cmd, p.items(), audit);
        } catch (RuntimeException e) {
            repo.markSubmitFailed(batchId, now());
            throw e;
        }
        try {
            return recordBatch(batchId, cmd, r, audit, p);
        } catch (RuntimeException e) {
            log.error(
                    "agent.ai batch {} submitted but not recorded: provider={} providerBatchId={}",
                    batchId,
                    r.providerCode(),
                    r.value());
            throw e;
        }
    }

    /** 调提供方前先落批次行（SUBMITTING，提供方与批次 id 尚空：provider_code 空串、provider_batch_id 暂用平台批次 id）。 */
    private long reserveBatch(AiBatchCommand cmd, PreparedBatch p) {
        long batchId = ids.nextId();
        LocalDateTime now = now();
        repo.insertBatch(
                new BatchRow(
                        batchId,
                        "",
                        "",
                        String.valueOf(batchId),
                        cmd.biz().identity().code(),
                        cmd.role(),
                        cmd.skill(),
                        cmd.purpose(),
                        p.items().size(),
                        cmd.schema().orElse(null),
                        STATUS_SUBMITTING,
                        0,
                        0),
                now.plus(FIRST_POLL),
                now);
        return batchId;
    }

    /** 本批的审计记录器（业务身份、角色、技能、提示词、档位与模型）。 */
    private AiCallAudit newAudit(AiBatchCommand cmd, String model) {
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

    /** 个人信息守卫：任一条变量命中记审计 PII_BLOCKED 并抛 AGT_PII_IN_PROMPT。 */
    private void guardPii(AiBatchCommand cmd, AiCallAudit audit) {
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
                throw AiRequests.piiBlocked(pii.get());
            }
        }
    }

    /** 渲染好的各条请求与按 customId 的输入摘要。 */
    private record PreparedBatch(List<BatchItem> items, Map<String, String> inputHashes) {}

    /** 逐条渲染提示词并组装请求，按批量折扣预估全部输入花费；超预算记 BUDGET_EXHAUSTED 并抛错。 */
    private PreparedBatch prepare(AiBatchCommand cmd, PromptTemplate template, String model, AiCallAudit audit) {
        BigDecimal discount = settings.batchDiscount();
        AiPricing price = settings.pricing(model);
        List<BatchItem> items = new ArrayList<>();
        Map<String, String> inputHashes = new HashMap<>();
        BigDecimal estimate = BigDecimal.ZERO;
        for (AiBatchCommand.Item item : cmd.items()) {
            PromptTemplate rendered = AiRequests.render(template, item.variables());
            inputHashes.put(item.customId(), Hashes.sha256(rendered.fullText()));
            estimate = estimate.add(price.estimateInput(rendered.fullText().length(), discount));
            items.add(new BatchItem(
                    item.customId(),
                    AiRequests.request(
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
        return new PreparedBatch(items, inputHashes);
    }

    /** 提交批次：业务身份绑定 Octopus 时经 AiChannelApi，否则经 SPI 接入包的批量能力；提供方出错记 FAILED 并抛 AGT_AI_UNAVAILABLE。 */
    private ProviderResult<String> invoke(AiBatchCommand cmd, List<BatchItem> items, AiCallAudit audit) {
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
                                AiRequests.meta(
                                        cmd.biz(), cmd.role(), cmd.skill(), cmd.promptCode(), cmd.promptVersion())));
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
        return r;
    }

    /** 一个事务里把预留的批次改为 IN_PROGRESS（1 分钟后首次轮询）并写每条的待定审计，返回批次 id。 */
    private long recordBatch(
            long batchId, AiBatchCommand cmd, ProviderResult<String> r, AiCallAudit audit, PreparedBatch p) {
        List<BatchItem> items = p.items();
        Map<String, String> inputHashes = p.inputHashes();
        LocalDateTime now = now();
        AiCallAudit itemAudit = audit.withProvider(r.providerCode());
        tx.executeWithoutResult(s -> {
            if (repo.markSubmitted(batchId, r.providerCode(), r.connectionId(), r.value(), now.plus(FIRST_POLL), now)
                    != 1) {
                throw new IllegalStateException("agent.ai batch " + batchId + " is no longer SUBMITTING");
            }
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

    /**
     * 轮询一个批次：按提交时记下的 providerCode 经 Octopus 或原接入包查状态，未结束则 5 分钟后再查。
     * 结束后取全部结果，成功的按批量折扣计价并判定输出，失败的记 FAILED 与错误类型；事务内按版本条件把批次标为结束，成功才回写各条审计并发布 AiBatchCompleted。
     * 标记成功后累加角色预算与花费指标；返回是否由本次结束（并发已被结束返回 false）。
     */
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
        Settled st = settle(b, results);
        int ok = st.ok();
        int ko = st.ko();
        BigDecimal cost = st.cost();
        Boolean done = markEnded(b, st);
        if (Boolean.TRUE.equals(done)) {
            budget.add(b.role(), cost);
            meters.counter("shop.agent.ai.cost.usd", "role", b.role()).increment(cost.doubleValue());
            log.info("agent.ai batch {} ended: succeeded={} failed={} cost={}", b.id(), ok, ko, cost);
        }
        return Boolean.TRUE.equals(done);
    }

    /** 批次结果汇总：成功 / 失败条数、总花费、待在结束事务里执行的各条审计回写与取时间。 */
    private record Settled(int ok, int ko, BigDecimal cost, List<Runnable> writes, LocalDateTime now) {}

    /** 逐条计价（批量折扣）并判定输出，失败的记 FAILED 与错误类型；只准备回写，不落库。 */
    private Settled settle(BatchRow b, List<BatchItemResult> results) {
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
                AiOutcome outcome = judge.judge(res, schema);
                writes.add(itemSucceeded(b, item, res, cost, outcome, now));
            } else {
                failed++;
                writes.add(itemFailed(b, item, now));
            }
        }
        return new Settled(succeeded, failed, total, writes, now);
    }

    /** 成功一条的审计回写（模型、输出摘要、用量、花费与判定）。 */
    private Runnable itemSucceeded(
            BatchRow b,
            BatchItemResult item,
            CompletionResult res,
            BigDecimal cost,
            AiOutcome outcome,
            LocalDateTime now) {
        return () -> repo.finishBatchItem(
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
                now);
    }

    /** 失败一条的审计回写（FAILED 与提供方给的结果、错误类型）。 */
    private Runnable itemFailed(BatchRow b, BatchItemResult item, LocalDateTime now) {
        return () -> repo.finishBatchItem(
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
                now);
    }

    /** 事务内按版本条件把批次标为结束，成功才回写各条审计并发布 AiBatchCompleted；并发已被结束返回 false。 */
    private Boolean markEnded(BatchRow b, Settled st) {
        int ok = st.ok();
        int ko = st.ko();
        LocalDateTime now = st.now();
        List<Runnable> writes = st.writes();
        return tx.execute(s -> {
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
    }

    List<AiBatchItemResult> batchResults(long batchId) {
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

    private com.yuanyuan.spi.runtime.ProviderCall<AiModelProvider> providerCall(BatchRow b) {
        return spi.provider(AiModelProvider.class, BizContext.of(b.bizCode()))
                .byCode(b.providerCode())
                .connection(b.connectionId());
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
