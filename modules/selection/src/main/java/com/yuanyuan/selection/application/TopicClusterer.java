package com.yuanyuan.selection.application;

import com.yuanyuan.agent.api.AiBatchCommand;
import com.yuanyuan.agent.api.AiBatchItemResult;
import com.yuanyuan.agent.api.AiCompletionApi;
import com.yuanyuan.agent.api.AiOutcome;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.selection.infrastructure.PipelineRepository;
import com.yuanyuan.selection.infrastructure.PipelineRepository.AiRunRow;
import com.yuanyuan.selection.infrastructure.PipelineRepository.SignalRow;
import com.yuanyuan.spi.trend.TextGuards;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 归一后的信号聚成趋势主题（平台 SPI 计划 X2 步骤 2；设计变更 platform-spi #624）：信号按（来源、文本、id）排序后每 {@code selection.cluster.chunk-size}
 * 条一组，一组一次 AI 调用（Haiku，提示词 {@code selection-cluster/v1}，输入只有信号文本、来源、类别提示与平台叶子类目清单，不含个人信息），
 * 缺省走批量接口（{@code purpose = selection.cluster}，五折），也可同步逐条。AI 没给结果的组（不可用、超预算、个人信息守卫、输出不合法）按「同一归一关键词即同一主题」
 * 的规则兜底，流水线不中断。
 *
 * <p>结果写库：同名（归一名）主题合并到已有 {@code sel_topic}（{@code last_seen} 更新），当天的信号关联先清后写（重跑幂等）；类目只认类目树里启用的叶子。
 */
@Component
class TopicClusterer {

    private static final Logger log = LoggerFactory.getLogger(TopicClusterer.class);

    static final String PROMPT = "selection-cluster";
    static final String PURPOSE = "selection.cluster";
    static final int MAX_TOPICS_PER_CHUNK = 40;

    static final String SCHEMA = """
            {"type":"object","properties":{"topics":{"type":"array","items":{"type":"object","properties":{\
            "name":{"type":"string"},"categoryId":{"type":"integer"},"searchTerms":{"type":"array","items":{"type":"string"}},\
            "sampleDesc":{"type":"string"},"signals":{"type":"array","items":{"type":"integer"}}},\
            "required":["name","categoryId","searchTerms","sampleDesc","signals"],"additionalProperties":false}}},\
            "required":["topics"],"additionalProperties":false}""";

    /** 一组信号（customId 在批次内唯一，序号从 0 起）。 */
    record Chunk(String customId, List<SignalRow> signals, Map<String, String> variables) {}

    /** 一个主题（信号是 sel_signal.id）。 */
    record Cluster(
            String name,
            String displayName,
            Long categoryId,
            List<String> searchTerms,
            String sampleDesc,
            List<Long> signalIds) {}

    private final SelectionAi ai;
    private final AiCompletionApi completions;
    private final PipelineRepository repo;
    private final IdGenerator ids;
    private final TransactionTemplate tx;
    private final JsonMapper json = JsonMapper.builder().build();

    TopicClusterer(
            SelectionAi ai,
            AiCompletionApi completions,
            PipelineRepository repo,
            IdGenerator ids,
            TransactionTemplate tx) {
        this.ai = ai;
        this.completions = completions;
        this.repo = repo;
        this.ids = ids;
        this.tx = tx;
    }

    List<Chunk> chunks(LocalDate bizDate, List<SignalRow> signals, CategoryIndex categories, int chunkSize) {
        List<Chunk> out = new ArrayList<>();
        String cats = categories.promptList();
        for (int i = 0; i < signals.size(); i += chunkSize) {
            List<SignalRow> part = signals.subList(i, Math.min(signals.size(), i + chunkSize));
            StringBuilder lines = new StringBuilder();
            for (int k = 0; k < part.size(); k++) {
                SignalRow s = part.get(k);
                lines.append(k)
                        .append('|')
                        .append(s.sourceCode())
                        .append('|')
                        .append(s.kind())
                        .append('|')
                        .append(clean(s.text()))
                        .append('|')
                        .append(clean(s.categoryHint() == null ? "" : s.categoryHint()))
                        .append('\n');
            }
            Map<String, String> vars = new TreeMap<>();
            vars.put("biz_date", bizDate.toString());
            vars.put("categories", cats.isEmpty() ? "(none)" : cats);
            vars.put("signals", lines.toString().strip());
            vars.put("max_topics", String.valueOf(MAX_TOPICS_PER_CHUNK));
            out.add(new Chunk("c" + (i / chunkSize), List.copyOf(part), vars));
        }
        return out;
    }

    /** 提交批次；网关拒绝（开关、预算、个人信息、不可用）时返回空，调用方改同步或规则兜底。 */
    Optional<Long> submitBatch(List<Chunk> chunks) {
        try {
            long id = completions.submitBatch(new AiBatchCommand(
                    SelectionAi.biz(),
                    SelectionAi.ROLE,
                    PURPOSE,
                    PURPOSE,
                    PROMPT,
                    1,
                    Optional.of(SCHEMA),
                    "LIGHT",
                    8192,
                    null,
                    chunks.stream()
                            .map(c -> new AiBatchCommand.Item(c.customId(), c.variables()))
                            .toList()));
            return Optional.of(id);
        } catch (BizException | IllegalArgumentException e) {
            log.warn("selection cluster batch not submitted: {}", e.getMessage());
            return Optional.empty();
        }
    }

    /** 取批次结果；批次未结束或取不到时返回空。各组按 customId 对应，缺的组为空串。 */
    Optional<Map<String, AiBatchItemResult>> batchResults(long batchId) {
        try {
            Map<String, AiBatchItemResult> m = new LinkedHashMap<>();
            for (AiBatchItemResult r : completions.batchResults(batchId)) {
                m.put(r.customId(), r);
            }
            return Optional.of(m);
        } catch (BizException e) {
            log.info("selection cluster batch {} not ready: {}", batchId, e.code());
            return Optional.empty();
        }
    }

    /**
     * 汇总各组：有批量结果的用批量结果，否则（或批量那条失败）同步调用一次（{@code syncCall}），再不行按规则兜底。
     *
     * @param batch 批量结果（同步模式为空）
     * @return 主题与本次实际用到的方式（BATCH / SYNC / RULE，取「最差」的那组）
     */
    Result cluster(
            LocalDate bizDate,
            List<Chunk> chunks,
            Optional<Map<String, AiBatchItemResult>> batch,
            boolean syncCall,
            CategoryIndex categories,
            LocalDateTime now) {
        List<Cluster> all = new ArrayList<>();
        String mode = batch.isPresent() ? "BATCH" : "SYNC";
        for (Chunk c : chunks) {
            Optional<String> text = Optional.empty();
            String model = "";
            String outcome;
            if (batch.isPresent()) {
                AiBatchItemResult r = batch.get().get(c.customId());
                outcome = r == null ? "FAILED" : r.outcome().name();
                if (r != null && r.outcome() == AiOutcome.OK) {
                    text = Optional.of(r.text());
                    model = r.model();
                }
                record(bizDate, c, outcome, model, text.orElse(null), r == null ? null : r.callId(), null, now);
            }
            if (text.isEmpty() && syncCall) {
                String hash = SelectionAi.inputHash(PROMPT, c.variables());
                Optional<AiRunRow> prior = repo.latestRun("DAY", bizDate.toEpochDay(), PURPOSE, hash, bizDate);
                if (prior.isPresent()) {
                    text = Optional.ofNullable(prior.get().outputJson());
                } else {
                    SelectionAi.Reply r = ai.complete(PURPOSE, PROMPT, c.variables(), SCHEMA, "LIGHT", 8192, 0);
                    record(bizDate, c, r.outcome(), r.model(), r.ok() ? r.text() : null, r.callId(), r.costUsd(), now);
                    if (r.ok()) {
                        text = Optional.of(r.text());
                    }
                }
            }
            List<Cluster> parsed = text.map(t -> parse(t, c, categories)).orElse(List.of());
            if (text.isEmpty()) {
                mode = "RULE";
                parsed = rule(c.signals());
            }
            all.addAll(parsed);
        }
        return new Result(merge(all), mode);
    }

    record Result(List<Cluster> clusters, String mode) {}

    private void record(
            LocalDate bizDate,
            Chunk c,
            String outcome,
            String model,
            String text,
            Long callId,
            java.math.BigDecimal cost,
            LocalDateTime now) {
        ObjectNode v = json.createObjectNode();
        v.put("customId", c.customId());
        ArrayNode ids = v.putArray("signalIds");
        c.signals().forEach(s -> ids.add(s.id()));
        repo.insertAiRun(
                this.ids.nextId(),
                "DAY",
                bizDate.toEpochDay(),
                bizDate,
                PURPOSE,
                model,
                PROMPT,
                1,
                SelectionAi.inputHash(PROMPT, c.variables()),
                outcome,
                validJson(text),
                null,
                v.toString(),
                cost,
                callId,
                now);
    }

    private String validJson(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return json.readTree(text).toString();
        } catch (RuntimeException e) {
            return null;
        }
    }

    List<Cluster> parse(String text, Chunk c, CategoryIndex categories) {
        JsonNode root;
        try {
            root = json.readTree(text);
        } catch (RuntimeException e) {
            return rule(c.signals());
        }
        List<Cluster> out = new ArrayList<>();
        Set<Integer> used = new LinkedHashSet<>();
        for (JsonNode t : root.path("topics")) {
            String display = t.path("name").asString("").strip();
            String name = normalizeName(display);
            if (name.length() < 2 || TextGuards.looksLikePii(display)) {
                continue;
            }
            List<Long> signalIds = new ArrayList<>();
            for (JsonNode ix : t.path("signals")) {
                int i = ix.asInt(-1);
                if (i >= 0 && i < c.signals().size() && used.add(i)) {
                    signalIds.add(c.signals().get(i).id());
                }
            }
            if (signalIds.isEmpty()) {
                continue;
            }
            List<String> terms = new ArrayList<>();
            for (JsonNode term : t.path("searchTerms")) {
                String s = term.asString("").strip();
                if (!s.isEmpty()
                        && s.length() <= 80
                        && !TextGuards.looksLikePii(s)
                        && !terms.contains(s)
                        && terms.size() < 5) {
                    terms.add(s);
                }
            }
            if (terms.isEmpty()) {
                terms.add(name);
            }
            long cat = t.path("categoryId").asLong(0);
            Long categoryId = categories.bySeq(cat).map(CategoryIndex.Info::id).orElse(null);
            String desc = t.path("sampleDesc").asString("").strip();
            if (desc.length() > 500 || TextGuards.looksLikePii(desc)) {
                desc = "";
            }
            out.add(new Cluster(name, truncate(display, 128), categoryId, terms, desc, signalIds));
        }
        return out;
    }

    /** 规则兜底：同一归一关键词即同一主题（搜索词 = 关键词，类目未映射）。 */
    static List<Cluster> rule(List<SignalRow> signals) {
        Map<String, List<SignalRow>> groups = new TreeMap<>();
        for (SignalRow s : signals) {
            String name = normalizeName(s.text());
            if (name.length() >= 2) {
                groups.computeIfAbsent(name, k -> new ArrayList<>()).add(s);
            }
        }
        List<Cluster> out = new ArrayList<>();
        groups.forEach((name, rows) -> out.add(new Cluster(
                name,
                truncate(rows.getFirst().text().strip(), 128),
                null,
                List.of(name),
                "",
                rows.stream().map(SignalRow::id).toList())));
        return out;
    }

    /** 不同组里同名的主题合并（信号并集，类目与描述取先出现的非空值），按名字排序。 */
    static List<Cluster> merge(List<Cluster> clusters) {
        Map<String, Cluster> m = new TreeMap<>();
        for (Cluster c : clusters) {
            m.merge(c.name(), c, (a, b) -> {
                List<Long> sig = new ArrayList<>(a.signalIds());
                b.signalIds().stream().filter(x -> !sig.contains(x)).forEach(sig::add);
                List<String> terms = new ArrayList<>(a.searchTerms());
                b.searchTerms().stream()
                        .filter(x -> !terms.contains(x) && terms.size() < 5)
                        .forEach(terms::add);
                return new Cluster(
                        a.name(),
                        a.displayName(),
                        a.categoryId() != null ? a.categoryId() : b.categoryId(),
                        terms,
                        a.sampleDesc().isEmpty() ? b.sampleDesc() : a.sampleDesc(),
                        sig);
            });
        }
        return List.copyOf(m.values());
    }

    /** 写库：当天的关联先清后写；同名主题合并。返回主题数。 */
    int apply(LocalDate bizDate, List<Cluster> clusters, LocalDateTime now) {
        return tx.execute(st -> {
            repo.unlinkDay(bizDate);
            int n = 0;
            for (Cluster c : clusters.stream()
                    .sorted(Comparator.comparing(Cluster::name))
                    .toList()) {
                String terms = json.valueToTree(c.searchTerms()).toString();
                long topicId;
                var existing = repo.topicByName(c.name());
                if (existing.isPresent()) {
                    topicId = existing.get().id();
                    repo.touchTopic(topicId, c.categoryId(), terms, c.sampleDesc(), bizDate, now);
                } else {
                    topicId = ids.nextId();
                    repo.insertTopic(
                            topicId, c.name(), c.displayName(), c.categoryId(), terms, c.sampleDesc(), bizDate, now);
                }
                for (Long s : c.signalIds()) {
                    repo.linkSignal(topicId, s, bizDate);
                }
                n++;
            }
            return n;
        });
    }

    static String normalizeName(String s) {
        if (s == null) {
            return "";
        }
        String n = s.toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]+", " ")
                .strip()
                .replaceAll("\\s+", " ");
        return truncate(n, 128);
    }

    private static String clean(String s) {
        return s.replace('|', ' ').replaceAll("\\s+", " ").strip();
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max).strip();
    }
}
