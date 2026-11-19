package com.yuanyuan.selection.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.selection.infrastructure.PipelineRepository;
import com.yuanyuan.selection.infrastructure.PipelineRepository.AiRunRow;
import com.yuanyuan.selection.infrastructure.PipelineRepository.TopicRow;
import com.yuanyuan.supply.api.SourceCatalogApi;
import com.yuanyuan.supply.api.SourceCatalogApi.SearchCommand;
import com.yuanyuan.supply.api.SourceCatalogApi.SearchItem;
import com.yuanyuan.supply.api.SupplierAdminApi;
import com.yuanyuan.supply.api.SupplyError;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 货源匹配（平台 SPI 计划 X2 步骤 3；设计变更 platform-spi #625）：主题的搜索词依次调 {@code SourceCatalogApi.search}（只经 supply :: api；CJ 的目录
 * 只返回美国仓、已验证库存的商品），按（供应商 id、搜索词顺序、目录顺序）去重攒到 {@code selection.match.search-size} 个；Haiku 按样例描述重排
 * （{@code selection-rerank/v1}，同一输入当天复用），留前 {@code selection.match.keep} 个写 {@code sel_candidate}。
 *
 * <p>供应商没有目录端口（SUP_CATALOG_UNSUPPORTED）跳过；目录不可用（SUP_CATALOG_UNAVAILABLE 等）时，该主题在其他供应商也没有结果就标
 * {@code CATALOG_UNAVAILABLE}（「货源暂不可用」），不阻塞其他主题。AI 重排不可用时保持目录顺序。
 */
@Component
class SourceMatcher {

    private static final Logger log = LoggerFactory.getLogger(SourceMatcher.class);

    static final String PROMPT = "selection-rerank";
    static final String PURPOSE = "selection.rerank";
    static final String SCHEMA = """
            {"type":"object","properties":{"order":{"type":"array","items":{"type":"integer"}}},\
            "required":["order"],"additionalProperties":false}""";

    static final String MATCHED = "MATCHED";
    static final String NO_MATCH = "NO_MATCH";
    static final String CATALOG_UNAVAILABLE = "CATALOG_UNAVAILABLE";

    record Found(long supplierId, SearchItem item) {}

    private final SourceCatalogApi catalog;
    private final SupplierAdminApi suppliers;
    private final SelectionAi ai;
    private final PipelineRepository repo;
    private final IdGenerator ids;
    private final JsonMapper json = JsonMapper.builder().build();

    SourceMatcher(
            SourceCatalogApi catalog,
            SupplierAdminApi suppliers,
            SelectionAi ai,
            PipelineRepository repo,
            IdGenerator ids) {
        this.catalog = catalog;
        this.suppliers = suppliers;
        this.ai = ai;
        this.repo = repo;
        this.ids = ids;
    }

    /** 参与匹配的供应商：配置了就用配置（按 id），否则全部启用中的供应商。 */
    List<Long> supplierIds(Set<Long> configured) {
        if (!configured.isEmpty()) {
            return configured.stream().sorted().toList();
        }
        return suppliers.listSuppliers().stream()
                .filter(s -> "ACTIVE".equals(s.status()))
                .map(SupplierAdminApi.SupplierView::supplierId)
                .sorted()
                .toList();
    }

    /** 匹配一个主题，返回写入的候选 id（按名次）。 */
    List<Long> match(
            TopicRow topic, List<Long> supplierIds, int searchSize, int keep, LocalDate bizDate, LocalDateTime now) {
        repo.dropTopicCandidates(topic.id(), bizDate, now);
        List<String> terms = terms(topic);
        List<Found> found = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        boolean unavailable = false;
        for (long supplierId : supplierIds) {
            for (String term : terms) {
                if (found.size() >= searchSize) {
                    break;
                }
                try {
                    var page = catalog.search(new SearchCommand(supplierId, term, null, 1, Math.min(100, searchSize)));
                    for (SearchItem it : page.items()) {
                        if (found.size() < searchSize
                                && it.extProductId() != null
                                && seen.add(supplierId + "|" + it.extProductId())) {
                            found.add(new Found(supplierId, it));
                        }
                    }
                } catch (BizException e) {
                    if (SupplyError.SUP_CATALOG_UNSUPPORTED.code().equals(e.code())) {
                        break;
                    }
                    log.warn("selection: catalog search failed for supplier {}: {}", supplierId, e.code());
                    unavailable = true;
                    break;
                }
            }
        }
        if (found.isEmpty()) {
            repo.setSourcing(topic.id(), unavailable ? CATALOG_UNAVAILABLE : NO_MATCH, bizDate, now);
            return List.of();
        }
        List<Found> ranked = rerank(topic, found, bizDate, now);
        List<Long> out = new ArrayList<>();
        for (int i = 0; i < Math.min(keep, ranked.size()); i++) {
            Found f = ranked.get(i);
            out.add(repo.upsertCandidate(
                    ids.nextId(),
                    topic.id(),
                    f.supplierId(),
                    f.item().extProductId(),
                    truncate(f.item().title() == null ? "" : f.item().title(), 255),
                    i + 1,
                    bizDate,
                    now));
        }
        repo.setSourcing(topic.id(), MATCHED, bizDate, now);
        return out;
    }

    List<String> terms(TopicRow topic) {
        List<String> out = new ArrayList<>();
        try {
            for (JsonNode n : json.readTree(topic.searchTermsJson())) {
                String s = n.asString("").strip();
                if (!s.isEmpty() && !out.contains(s)) {
                    out.add(s);
                }
            }
        } catch (RuntimeException e) {
            // 没有可用的搜索词时用主题名
        }
        if (out.isEmpty()) {
            out.add(topic.displayName());
        }
        return out;
    }

    private List<Found> rerank(TopicRow topic, List<Found> found, LocalDate bizDate, LocalDateTime now) {
        if (found.size() == 1) {
            return found;
        }
        StringBuilder items = new StringBuilder();
        for (int i = 0; i < found.size(); i++) {
            SearchItem it = found.get(i).item();
            items.append(i)
                    .append('|')
                    .append(clean(it.title()))
                    .append('|')
                    .append(it.minCost() == null ? "" : it.minCost().toPlainString())
                    .append('\n');
        }
        Map<String, String> vars = new TreeMap<>();
        vars.put("topic", topic.displayName());
        vars.put("sample_desc", topic.sampleDesc().isBlank() ? topic.displayName() : topic.sampleDesc());
        vars.put("items", items.toString().strip());
        String hash = SelectionAi.inputHash(PROMPT, vars);
        Optional<String> text =
                repo.latestRun("TOPIC", topic.id(), PURPOSE, hash, bizDate).map(AiRunRow::outputJson);
        if (text.isEmpty()) {
            SelectionAi.Reply r = ai.complete(PURPOSE, PROMPT, vars, SCHEMA, "LIGHT", 1024, 0);
            repo.insertAiRun(
                    ids.nextId(),
                    "TOPIC",
                    topic.id(),
                    bizDate,
                    PURPOSE,
                    r.model(),
                    PROMPT,
                    1,
                    hash,
                    r.outcome(),
                    r.ok() ? r.text() : null,
                    null,
                    null,
                    r.costUsd(),
                    r.callId(),
                    now);
            if (r.ok()) {
                text = Optional.of(r.text());
            }
        }
        return text.map(t -> order(t, found)).orElse(found);
    }

    /** AI 给的顺序：合法且不重复的序号在前，漏掉的按目录顺序补在后面。 */
    List<Found> order(String text, List<Found> found) {
        List<Found> out = new ArrayList<>();
        Set<Integer> used = new LinkedHashSet<>();
        try {
            for (JsonNode n : json.readTree(text).path("order")) {
                int i = n.asInt(-1);
                if (i >= 0 && i < found.size() && used.add(i)) {
                    out.add(found.get(i));
                }
            }
        } catch (RuntimeException e) {
            return found;
        }
        for (int i = 0; i < found.size(); i++) {
            if (!used.contains(i)) {
                out.add(found.get(i));
            }
        }
        return out;
    }

    private static String clean(String s) {
        return s == null ? "" : s.replace('|', ' ').replaceAll("\\s+", " ").strip();
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
