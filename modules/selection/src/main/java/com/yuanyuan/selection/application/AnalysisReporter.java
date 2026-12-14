package com.yuanyuan.selection.application;

import com.yuanyuan.agent.api.AiCitation;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.selection.domain.LandedCost;
import com.yuanyuan.selection.domain.ScoreModel;
import com.yuanyuan.selection.domain.ScoreWeights;
import com.yuanyuan.selection.infrastructure.PipelineRepository;
import com.yuanyuan.selection.infrastructure.PipelineRepository.AiRunRow;
import com.yuanyuan.selection.infrastructure.PipelineRepository.CandidateRow;
import com.yuanyuan.selection.infrastructure.PipelineRepository.ScoreRow;
import com.yuanyuan.selection.infrastructure.PipelineRepository.SignalRow;
import com.yuanyuan.selection.infrastructure.PipelineRepository.TopicRow;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * AI 分析报告（平台 SPI 计划 X2 步骤 7；选品页「AI 分析」；设计变更 platform-spi #627–#628）：综合分前 {@code selection.report.top-n} 名，
 * 同一候选 {@code selection.report.reuse-days} 天内有成功报告就复用（REUSED，只按今天的成本重算数字），否则调 Sonnet（STANDARD 档，
 * {@code selection-analysis/v1}，服务端网页搜索最多 {@code selection.report.max-searches} 次，结构化输出 = 选品页 {@code ProductAnalysis}）。
 *
 * <p>双重校验：竞品价格、引用只认 https 且出现在网关返回的引用或报告自己的引用清单里的链接，其余记「未核实」；报告的推荐价与区间上下沿由代码按同一成本公式
 * 各算一遍毛利放进 {@code verification}。只此一处用 AI 输出改分：已核实的竞品价格重算「竞争与价格位置」，再按分数重排当天名次。
 * 开关 {@code selection.ai-report} 关闭、网关不可用、超预算或输出不合法时报告标 NOT_GENERATED（资源 key {@code SELECTION_REPORT_STATUS.NOT_GENERATED}），
 * 列表、分数与测算照常。
 */
@Component
class AnalysisReporter {

    static final String PROMPT = "selection-analysis";
    static final String PURPOSE = "selection.analysis";

    static final String GENERATED = "GENERATED";
    static final String REUSED = "REUSED";
    static final String NOT_GENERATED = "NOT_GENERATED";
    static final String NOT_REQUESTED = "NOT_REQUESTED";

    static final String SCHEMA = """
            {"type":"object","properties":{\
            "outlook":{"type":"string","enum":["STRONG","PROMISING","UNCERTAIN","WEAK"]},\
            "outlookSummary":{"type":"string"},\
            "trend":{"type":"object","properties":{"stage":{"type":"string","enum":["EMERGING","PEAKING","MATURE","FADING"]},\
            "seasonality":{"type":"string"}},"required":["stage","seasonality"],"additionalProperties":false},\
            "price":{"type":"object","properties":{"low":{"type":"number"},"high":{"type":"number"},"recommended":{"type":"number"},\
            "rationale":{"type":"string"},"competitorPrices":{"type":"array","items":{"type":"object","properties":{\
            "price":{"type":"number"},"url":{"type":"string"},"title":{"type":"string"}},"required":["price","url","title"],\
            "additionalProperties":false}}},"required":["low","high","recommended","rationale","competitorPrices"],\
            "additionalProperties":false},\
            "expectation":{"type":"object","properties":{"sales30dLow":{"type":"integer"},"sales30dHigh":{"type":"integer"},\
            "conversionLow":{"type":"number"},"conversionHigh":{"type":"number"}},\
            "required":["sales30dLow","sales30dHigh","conversionLow","conversionHigh"],"additionalProperties":false},\
            "risks":{"type":"array","items":{"type":"object","properties":{\
            "type":{"type":"string","enum":["IP","SAFETY","LOGISTICS","RETURN","SEASONAL","COMPETITION"]},\
            "description":{"type":"string"},"severity":{"type":"string","enum":["LOW","MEDIUM","HIGH"]}},\
            "required":["type","description","severity"],"additionalProperties":false}},\
            "recommendation":{"type":"object","properties":{"action":{"type":"string","enum":["LIST","WATCH","SKIP"]},\
            "reason":{"type":"string"}},"required":["action","reason"],"additionalProperties":false},\
            "citations":{"type":"array","items":{"type":"object","properties":{"url":{"type":"string"},"excerpt":{"type":"string"}},\
            "required":["url","excerpt"],"additionalProperties":false}}},\
            "required":["outlook","outlookSummary","trend","price","expectation","risks","recommendation","citations"],\
            "additionalProperties":false}""";

    record Counts(int generated, int reused, int notGenerated) {}

    private final PipelineRepository repo;
    private final SelectionAi ai;
    private final CandidateScorer scorer;
    private final IdGenerator ids;
    private final TransactionTemplate tx;
    private final JsonMapper json = JsonMapper.builder().build();

    AnalysisReporter(
            PipelineRepository repo, SelectionAi ai, CandidateScorer scorer, IdGenerator ids, TransactionTemplate tx) {
        this.repo = repo;
        this.ai = ai;
        this.scorer = scorer;
        this.ids = ids;
        this.tx = tx;
    }

    /**
     * 为业务日排名前 selection.report.top-n 的候选生成 AI 分析报告，其余标 NOT_REQUESTED；
     * 开关 selection.ai-report 关闭或候选不存在标 NOT_GENERATED。
     * selection.report.reuse-days 天内已有成功报告时复用（REUSED），否则调 STANDARD 档提示词 selection-analysis（检索次数上限
     * selection.report.max-searches），
     * 写一条 sel_ai_run，调用失败或输出不是合法 JSON 标 NOT_GENERATED。
     * 报告经双重校验后把结果写回 sel_ai_run.verification，只用已核实的竞品价格重算竞争维；最后在一个事务里回写 sel_score 的分数与报告状态，并按新总分重排名次。
     */
    Counts report(LocalDate bizDate, CategoryIndex categories, PipelineSettings s, LocalDateTime now) {
        List<ScoreRow> scores = repo.scoresOf(bizDate);
        int topN = s.reportTopN();
        boolean enabled = s.reportEnabled();
        ScoreWeights weights = s.weights();
        LandedCost.Params params = s.costParams();
        int generated = 0;
        int reused = 0;
        int notGenerated = 0;
        List<Updated> updates = new ArrayList<>();
        for (ScoreRow sc : scores) {
            if (sc.rankNo() > topN) {
                updates.add(new Updated(sc, sc.total(), sc.weighted(), sc.dimensionsJson(), NOT_REQUESTED, null));
                continue;
            }
            CandidateRow c = repo.candidate(sc.candidateId()).orElse(null);
            if (c == null || !enabled) {
                updates.add(new Updated(sc, sc.total(), sc.weighted(), sc.dimensionsJson(), NOT_GENERATED, null));
                notGenerated++;
                continue;
            }
            Optional<AiRunRow> prior = s.reportReuseDays() > 0
                    ? repo.latestOkAnalysis(c.id(), bizDate.minusDays(s.reportReuseDays() - 1L))
                    : Optional.empty();
            String status;
            long runId;
            String output;
            List<String> citedUrls;
            if (prior.isPresent()) {
                status = REUSED;
                runId = prior.get().id();
                output = prior.get().outputJson();
                citedUrls = urls(prior.get().citationsJson());
            } else {
                Optional<Fresh> fresh = generateReport(sc, c, categories, s, bizDate, now);
                if (fresh.isEmpty()) {
                    updates.add(new Updated(sc, sc.total(), sc.weighted(), sc.dimensionsJson(), NOT_GENERATED, null));
                    notGenerated++;
                    continue;
                }
                status = GENERATED;
                runId = fresh.get().runId();
                output = fresh.get().output();
                citedUrls = fresh.get().citedUrls();
            }
            updates.add(verifyAndRescore(sc, c, status, runId, output, citedUrls, params, weights));
            if (status.equals(GENERATED)) {
                generated++;
            } else {
                reused++;
            }
        }
        saveRanked(updates);
        return new Counts(generated, reused, notGenerated);
    }

    /** 报告后要回写 sel_score 的一行：分数、维度、报告状态与 AI 调用 id。 */
    private record Updated(
            ScoreRow row, BigDecimal total, BigDecimal weighted, String dims, String status, Long runId) {}

    /** 新生成的报告：AI 调用 id、报告原文与引用链接。 */
    private record Fresh(long runId, String output, List<String> citedUrls) {}

    /** 调 AI 生成新报告并写一条 sel_ai_run；调用失败或输出不是合法 JSON 时返回空。 */
    private Optional<Fresh> generateReport(
            ScoreRow sc,
            CandidateRow c,
            CategoryIndex categories,
            PipelineSettings s,
            LocalDate bizDate,
            LocalDateTime now) {
        TopicRow topic = repo.topic(c.topicId()).orElse(null);
        Map<String, String> vars = variables(c, topic, sc, categories, s, bizDate);
        SelectionAi.Reply r = ai.complete(PURPOSE, PROMPT, vars, SCHEMA, "STANDARD", 8192, s.reportMaxSearches());
        long runId = ids.nextId();
        String citations = citationsJson(r.citations());
        repo.insertAiRun(
                runId,
                "CANDIDATE",
                c.id(),
                bizDate,
                PURPOSE,
                r.model(),
                PROMPT,
                1,
                r.inputHash(),
                r.outcome(),
                r.ok() ? validJson(r.text()) : null,
                citations,
                null,
                r.costUsd(),
                r.callId(),
                now);
        if (!r.ok() || validJson(r.text()) == null) {
            return Optional.empty();
        }
        String output = r.text();
        List<String> citedUrls = r.citations().stream().map(AiCitation::url).toList();
        return Optional.of(new Fresh(runId, output, citedUrls));
    }

    /** 双重校验报告并把结果写回 sel_ai_run.verification，只用已核实的竞品价格重算竞争维。 */
    private Updated verifyAndRescore(
            ScoreRow sc,
            CandidateRow c,
            String status,
            long runId,
            String output,
            List<String> citedUrls,
            LandedCost.Params params,
            ScoreWeights weights) {
        JsonNode report = json.readTree(output);
        Verification v = verify(report, citedUrls, c, params);
        repo.updateAiRunVerification(runId, v.json());
        // 只用已核实的竞品价格重算竞争维
        ScoreModel.Score rescored = rescore(sc, v.verifiedPrices(), weights);
        return new Updated(
                sc, rescored.total(), rescored.weighted(), scorer.dimensionsJson(rescored, weights), status, runId);
    }

    /** 按新总分倒序（同分按候选 id）在一个事务里回写 sel_score 的分数、报告状态与名次。 */
    private void saveRanked(List<Updated> updates) {
        List<Updated> ranked = updates.stream()
                .sorted(Comparator.comparing(Updated::total)
                        .reversed()
                        .thenComparingLong(u -> u.row().candidateId()))
                .toList();
        tx.executeWithoutResult(st -> {
            int rank = 1;
            for (Updated u : ranked) {
                repo.updateScoreAfterReport(u.row().id(), u.total(), u.weighted(), u.dims(), u.status(), u.runId());
                repo.updateRank(u.row().id(), rank++);
            }
        });
    }

    // ---------------------------------------------------------------- 提示变量（只放内部数字、州与邮编前 3 位）

    /**
     * 组装分析报告提示词的变量：主题名、候选标题、类目路径（未映射为 (unmapped)）、货源成本、运费、到手成本、建议价、毛利额与毛利率（百分比一位小数），
     * cost_detail 里的库存与送达天数、参考州与邮编前 3 位、各维度分数，以及当天该主题信号里最多 8 条 https 证据（来源|标题|链接）。
     */
    Map<String, String> variables(
            CandidateRow c,
            TopicRow topic,
            ScoreRow sc,
            CategoryIndex categories,
            PipelineSettings s,
            LocalDate bizDate) {
        Map<String, String> v = new TreeMap<>();
        v.put("topic", topic == null ? "" : topic.displayName());
        v.put("title", c.title());
        v.put(
                "category",
                topic == null
                        ? "(unmapped)"
                        : categories
                                .leaf(topic.platformCategoryId())
                                .map(CategoryIndex.Info::path)
                                .orElse("(unmapped)"));
        v.put("source_cost", plain(c.sourceCost()));
        v.put("shipping", plain(c.shippingCost()));
        v.put("landed_cost", plain(c.landedCost()));
        v.put("suggested_price", plain(c.suggestedPrice()));
        v.put("margin_amount", plain(c.marginAmount()));
        v.put(
                "margin_rate",
                c.marginRate() == null
                        ? ""
                        : c.marginRate().multiply(BigDecimal.valueOf(100)).setScale(1, RoundingMode.HALF_UP) + "%");
        JsonNode detail = parse(c.costDetailJson());
        v.put("stock", detail.path("stock").asString(""));
        v.put("delivery_days", detail.path("shippingMaxDays").asString(""));
        v.put("dest_state", s.referenceState());
        String zip = s.referenceZip();
        v.put("dest_zip3", zip.length() >= 3 ? zip.substring(0, 3) : zip);
        StringBuilder dims = new StringBuilder();
        for (JsonNode d : parse(sc.dimensionsJson())) {
            if (!dims.isEmpty()) {
                dims.append(", ");
            }
            dims.append(d.path("code").asString(""))
                    .append(' ')
                    .append(d.path("score").asString(""));
        }
        v.put("dimensions", dims.toString());
        StringBuilder ev = new StringBuilder();
        if (topic != null) {
            int n = 0;
            for (SignalRow r : repo.topicSignals(topic.id(), bizDate, bizDate)) {
                for (JsonNode e : parse(r.evidenceJson())) {
                    String url = e.path("url").asString("");
                    if (n < 8 && url.startsWith("https://")) {
                        ev.append(r.sourceCode())
                                .append('|')
                                .append(e.path("title").asString("").replace('|', ' '))
                                .append('|')
                                .append(url)
                                .append('\n');
                        n++;
                    }
                }
            }
        }
        v.put("evidence", ev.isEmpty() ? "(none)" : ev.toString().strip());
        return v;
    }

    // ---------------------------------------------------------------- 双重校验

    record Verification(String json, List<BigDecimal> verifiedPrices) {}

    Verification verify(JsonNode report, List<String> gatewayCitations, CandidateRow c, LandedCost.Params params) {
        Set<String> cited = new LinkedHashSet<>();
        gatewayCitations.stream().filter(AnalysisReporter::https).forEach(cited::add);
        for (JsonNode ci : report.path("citations")) {
            String u = ci.path("url").asString("");
            if (https(u)) {
                cited.add(u);
            }
        }
        ObjectNode out = json.createObjectNode();
        ArrayNode unverified = out.putArray("unverified");
        List<BigDecimal> prices = new ArrayList<>();
        for (JsonNode cp : report.path("price").path("competitorPrices")) {
            String u = cp.path("url").asString("");
            BigDecimal p = decimal(cp.path("price"));
            if (p.signum() > 0 && https(u) && cited.contains(u)) {
                prices.add(p.setScale(2, RoundingMode.HALF_UP));
            } else {
                unverified.addObject().put("field", "price.competitorPrices").put("url", u);
            }
        }
        out.put("verifiedPriceCount", prices.size());
        ObjectNode margins = out.putObject("marginsAtAiPrices");
        if (c.sourceCost() != null && c.shippingCost() != null) {
            Money cost = Money.of(c.sourceCost(), SiteContext.currency());
            Money ship = Money.of(c.shippingCost(), SiteContext.currency());
            for (String k : List.of("recommended", "low", "high")) {
                BigDecimal p = decimal(report.path("price").path(k));
                if (p.signum() > 0) {
                    LandedCost.Breakdown b = LandedCost.at(cost, ship, Money.of(p, SiteContext.currency()), params);
                    margins.putObject(k)
                            .put("price", b.price().toPlainString())
                            .put("marginAmount", b.marginAmount().toPlainString())
                            .put("marginRate", b.marginRate().toPlainString())
                            .put("meetsFloor", b.marginRate().compareTo(params.marginFloor()) >= 0);
                }
            }
        }
        return new Verification(out.toString(), prices);
    }

    private ScoreModel.Score rescore(ScoreRow sc, List<BigDecimal> prices, ScoreWeights weights) {
        // 其余五维沿用打分时的值，只重算竞争维
        List<ScoreModel.Dimension> dims = new ArrayList<>();
        BigDecimal suggested = repo.candidate(sc.candidateId())
                .map(CandidateRow::suggestedPrice)
                .orElse(BigDecimal.ZERO);
        for (JsonNode d : parse(sc.dimensionsJson())) {
            String code = d.path("code").asString("");
            if (code.equals(ScoreWeights.COMPETITION)) {
                dims.add(ScoreModel.competition(prices, suggested));
            } else {
                List<String> args = new ArrayList<>();
                d.path("basisArgs").forEach(a -> args.add(a.asString("")));
                dims.add(new ScoreModel.Dimension(
                        code, decimal(d.path("score")), d.path("basisKey").asString(""), args));
            }
        }
        return ScoreModel.combine(dims, sc.sourceCount(), weights);
    }

    // ---------------------------------------------------------------- 小工具

    private static boolean https(String u) {
        if (u == null || !u.startsWith("https://")) {
            return false;
        }
        try {
            return URI.create(u).getHost() != null;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private String citationsJson(List<AiCitation> citations) {
        ArrayNode a = json.createArrayNode();
        citations.forEach(c -> a.addObject().put("url", c.url()).put("title", c.title()));
        return a.toString();
    }

    private List<String> urls(String citationsJson) {
        List<String> out = new ArrayList<>();
        parse(citationsJson).forEach(n -> out.add(n.path("url").asString("")));
        return out;
    }

    private JsonNode parse(String s) {
        if (s == null || s.isBlank()) {
            return json.createObjectNode();
        }
        try {
            return json.readTree(s);
        } catch (RuntimeException e) {
            return json.createObjectNode();
        }
    }

    private String validJson(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return json.readTree(s).toString();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static BigDecimal decimal(JsonNode n) {
        if (n == null || n.isMissingNode() || n.isNull()) {
            return BigDecimal.ZERO;
        }
        try {
            return n.isNumber() ? n.decimalValue() : new BigDecimal(n.asString("0"));
        } catch (RuntimeException e) {
            return BigDecimal.ZERO;
        }
    }

    private static String plain(BigDecimal b) {
        return b == null ? "" : b.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }
}
