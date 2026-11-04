package com.yuanyuan.web.admin.cms;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.search.api.SearchOpsAdminApi;
import com.yuanyuan.search.api.SearchOpsAdminApi.HotTermView;
import com.yuanyuan.search.api.SearchOpsAdminApi.QueryStatView;
import com.yuanyuan.search.api.SearchOpsAdminApi.SaveHotTermCommand;
import com.yuanyuan.search.api.SearchOpsAdminApi.SaveSuggestTermCommand;
import com.yuanyuan.search.api.SearchOpsAdminApi.SaveSynonymCommand;
import com.yuanyuan.search.api.SearchOpsAdminApi.SaveTermRuleCommand;
import com.yuanyuan.search.api.SearchOpsAdminApi.SuggestTermView;
import com.yuanyuan.search.api.SearchOpsAdminApi.SynonymView;
import com.yuanyuan.search.api.SearchOpsAdminApi.TermRuleView;
import com.yuanyuan.search.api.TermAction;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 搜索运营（管理后台 #4，权限 search:ops，写操作记审计）：同义词、搜索词干预、热搜词、联想词干预、查询与零结果报表、运行状态。
 * id 一律字符串；DTO 带 SearchOps 前缀（OpenAPI schema 按类名去重）。
 */
@Tag(name = "admin-search-ops")
@RestController
@RequestMapping("/api/admin/v1/search/ops")
@RequirePermission(Permissions.SEARCH_OPS)
class SearchOpsAdminController {

    private final SearchOpsAdminApi ops;
    private final AuditApi audit;

    SearchOpsAdminController(SearchOpsAdminApi ops, AuditApi audit) {
        this.ops = ops;
        this.audit = audit;
    }

    // ---------- 同义词 ----------

    record SearchOpsSynonym(String id, String terms, String status, int version, Instant updatedAt) {
        static SearchOpsSynonym of(SynonymView v) {
            return new SearchOpsSynonym(String.valueOf(v.id()), v.terms(), v.status(), v.version(), v.updatedAt());
        }
    }

    record SearchOpsSynonymRequest(String terms, String status, Integer version) {}

    @Operation(operationId = "searchOpsListSynonyms", summary = "同义词列表")
    @GetMapping("/synonyms")
    List<SearchOpsSynonym> synonyms() {
        return ops.listSynonyms().stream().map(SearchOpsSynonym::of).toList();
    }

    @Operation(operationId = "searchOpsCreateSynonym", summary = "新建同义词（下次建索引生效，立即生效用 apply）")
    @PostMapping("/synonyms")
    @ResponseStatus(HttpStatus.CREATED)
    SearchOpsSynonym createSynonym(@RequestBody SearchOpsSynonymRequest r, HttpServletRequest http) {
        SynonymView v = ops.saveSynonym(new SaveSynonymCommand(null, null, r.terms(), r.status(), operator(http)));
        record(http, "search:ops:synonym", v.id());
        return SearchOpsSynonym.of(v);
    }

    @Operation(operationId = "searchOpsUpdateSynonym", summary = "修改或上下线同义词（条件更新 version）")
    @PutMapping("/synonyms/{id}")
    SearchOpsSynonym updateSynonym(
            @PathVariable String id, @RequestBody SearchOpsSynonymRequest r, HttpServletRequest http) {
        SynonymView v =
                ops.saveSynonym(new SaveSynonymCommand(id(id), r.version(), r.terms(), r.status(), operator(http)));
        record(http, "search:ops:synonym", v.id());
        return SearchOpsSynonym.of(v);
    }

    record SearchOpsRebuild(String index) {}

    @Operation(operationId = "searchOpsApplySynonyms", summary = "同义词立即生效：触发全量重建（已有重建进行中 409）")
    @PostMapping("/synonyms/apply")
    @ResponseStatus(HttpStatus.ACCEPTED)
    SearchOpsRebuild applySynonyms(HttpServletRequest http) {
        String index = ops.applySynonyms();
        audit(http, "search:ops:synonym-apply", index);
        return new SearchOpsRebuild(index);
    }

    // ---------- 搜索词干预 ----------

    record SearchOpsTermRule(
            String id,
            String query,
            TermAction action,
            List<String> productIds,
            String url,
            String field,
            String value,
            BigDecimal factor,
            Instant startAt,
            Instant endAt,
            String status,
            int version,
            Instant updatedAt) {
        static SearchOpsTermRule of(TermRuleView v) {
            return new SearchOpsTermRule(
                    String.valueOf(v.id()),
                    v.query(),
                    v.action(),
                    v.productIds().stream().map(String::valueOf).toList(),
                    v.url(),
                    v.field(),
                    v.value(),
                    v.factor(),
                    v.startAt(),
                    v.endAt(),
                    v.status(),
                    v.version(),
                    v.updatedAt());
        }
    }

    record SearchOpsTermRuleRequest(
            String query,
            TermAction action,
            List<String> productIds,
            String url,
            String field,
            String value,
            BigDecimal factor,
            Instant startAt,
            Instant endAt,
            String status,
            Integer version) {}

    private SaveTermRuleCommand command(Long id, SearchOpsTermRuleRequest r, HttpServletRequest http) {
        return new SaveTermRuleCommand(
                id,
                r.version(),
                r.query(),
                r.action(),
                r.productIds() == null
                        ? null
                        : r.productIds().stream()
                                .map(SearchOpsAdminController::id)
                                .toList(),
                r.url(),
                r.field(),
                r.value(),
                r.factor(),
                r.startAt(),
                r.endAt(),
                r.status(),
                operator(http));
    }

    @Operation(operationId = "searchOpsListTermRules", summary = "搜索词干预列表（可按词过滤）")
    @GetMapping("/term-rules")
    List<SearchOpsTermRule> termRules(@RequestParam(required = false) String query) {
        return ops.listTermRules(query).stream().map(SearchOpsTermRule::of).toList();
    }

    @Operation(operationId = "searchOpsCreateTermRule", summary = "新建搜索词干预（PIN / BOOST / BURY / REDIRECT / BLOCK）")
    @PostMapping("/term-rules")
    @ResponseStatus(HttpStatus.CREATED)
    SearchOpsTermRule createTermRule(@RequestBody SearchOpsTermRuleRequest r, HttpServletRequest http) {
        TermRuleView v = ops.saveTermRule(command(null, r, http));
        record(http, "search:ops:term-rule", v.id());
        return SearchOpsTermRule.of(v);
    }

    @Operation(operationId = "searchOpsUpdateTermRule", summary = "修改或上下线搜索词干预（条件更新 version）")
    @PutMapping("/term-rules/{id}")
    SearchOpsTermRule updateTermRule(
            @PathVariable String id, @RequestBody SearchOpsTermRuleRequest r, HttpServletRequest http) {
        TermRuleView v = ops.saveTermRule(command(id(id), r, http));
        record(http, "search:ops:term-rule", v.id());
        return SearchOpsTermRule.of(v);
    }

    // ---------- 热搜词 ----------

    record SearchOpsHotTerm(
            String id,
            String term,
            String source,
            int sort,
            Instant startAt,
            Instant endAt,
            String status,
            int version,
            Instant updatedAt) {
        static SearchOpsHotTerm of(HotTermView v) {
            return new SearchOpsHotTerm(
                    String.valueOf(v.id()),
                    v.term(),
                    v.source(),
                    v.sort(),
                    v.startAt(),
                    v.endAt(),
                    v.status(),
                    v.version(),
                    v.updatedAt());
        }
    }

    record SearchOpsHotTermRequest(
            String term, Integer sort, Instant startAt, Instant endAt, String status, Integer version) {}

    private SaveHotTermCommand command(Long id, SearchOpsHotTermRequest r, HttpServletRequest http) {
        return new SaveHotTermCommand(
                id,
                r.version(),
                r.term(),
                r.sort() == null ? 100 : r.sort(),
                r.startAt(),
                r.endAt(),
                r.status(),
                operator(http));
    }

    @Operation(operationId = "searchOpsListHotTerms", summary = "热搜词列表（运营配置 + 统计合成）")
    @GetMapping("/hot-terms")
    List<SearchOpsHotTerm> hotTerms() {
        return ops.listHotTerms().stream().map(SearchOpsHotTerm::of).toList();
    }

    @Operation(operationId = "searchOpsCreateHotTerm", summary = "新建热搜词")
    @PostMapping("/hot-terms")
    @ResponseStatus(HttpStatus.CREATED)
    SearchOpsHotTerm createHotTerm(@RequestBody SearchOpsHotTermRequest r, HttpServletRequest http) {
        HotTermView v = ops.saveHotTerm(command(null, r, http));
        record(http, "search:ops:hot-term", v.id());
        return SearchOpsHotTerm.of(v);
    }

    @Operation(operationId = "searchOpsUpdateHotTerm", summary = "修改热搜词（统计合成的词只能上下线）")
    @PutMapping("/hot-terms/{id}")
    SearchOpsHotTerm updateHotTerm(
            @PathVariable String id, @RequestBody SearchOpsHotTermRequest r, HttpServletRequest http) {
        HotTermView v = ops.saveHotTerm(command(id(id), r, http));
        record(http, "search:ops:hot-term", v.id());
        return SearchOpsHotTerm.of(v);
    }

    // ---------- 联想词干预 ----------

    record SearchOpsSuggestTerm(
            String id,
            String term,
            String action,
            String targetCategoryId,
            int weight,
            String status,
            int version,
            Instant updatedAt) {
        static SearchOpsSuggestTerm of(SuggestTermView v) {
            return new SearchOpsSuggestTerm(
                    String.valueOf(v.id()),
                    v.term(),
                    v.action(),
                    v.targetCategoryId() == null ? null : String.valueOf(v.targetCategoryId()),
                    v.weight(),
                    v.status(),
                    v.version(),
                    v.updatedAt());
        }
    }

    record SearchOpsSuggestTermRequest(
            String term, String action, String targetCategoryId, Integer weight, String status, Integer version) {}

    private SaveSuggestTermCommand command(Long id, SearchOpsSuggestTermRequest r, HttpServletRequest http) {
        return new SaveSuggestTermCommand(
                id,
                r.version(),
                r.term(),
                r.action(),
                r.targetCategoryId() == null || r.targetCategoryId().isBlank() ? null : id(r.targetCategoryId()),
                r.weight() == null ? 100 : r.weight(),
                r.status(),
                operator(http));
    }

    @Operation(operationId = "searchOpsListSuggestTerms", summary = "联想词干预列表")
    @GetMapping("/suggest-terms")
    List<SearchOpsSuggestTerm> suggestTerms() {
        return ops.listSuggestTerms().stream().map(SearchOpsSuggestTerm::of).toList();
    }

    @Operation(operationId = "searchOpsCreateSuggestTerm", summary = "新建联想词干预（ADD 增加 / HIDE 隐藏）")
    @PostMapping("/suggest-terms")
    @ResponseStatus(HttpStatus.CREATED)
    SearchOpsSuggestTerm createSuggestTerm(@RequestBody SearchOpsSuggestTermRequest r, HttpServletRequest http) {
        SuggestTermView v = ops.saveSuggestTerm(command(null, r, http));
        record(http, "search:ops:suggest-term", v.id());
        return SearchOpsSuggestTerm.of(v);
    }

    @Operation(operationId = "searchOpsUpdateSuggestTerm", summary = "修改或上下线联想词干预")
    @PutMapping("/suggest-terms/{id}")
    SearchOpsSuggestTerm updateSuggestTerm(
            @PathVariable String id, @RequestBody SearchOpsSuggestTermRequest r, HttpServletRequest http) {
        SuggestTermView v = ops.saveSuggestTerm(command(id(id), r, http));
        record(http, "search:ops:suggest-term", v.id());
        return SearchOpsSuggestTerm.of(v);
    }

    @Operation(operationId = "searchOpsSyncSuggestTerms", summary = "立即同步联想词到索引（平时每 5 分钟）")
    @PostMapping("/suggest-terms/sync")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void syncSuggestTerms(HttpServletRequest http) {
        ops.syncSuggestTerms();
        audit(http, "search:ops:suggest-sync", "suggest_term");
    }

    // ---------- 报表与状态 ----------

    record SearchOpsQueryStat(String query, long searchCount, long zeroResultCount, long clickCount) {
        static SearchOpsQueryStat of(QueryStatView v) {
            return new SearchOpsQueryStat(v.query(), v.searchCount(), v.zeroResultCount(), v.clickCount());
        }
    }

    record SearchOpsQueryReport(List<SearchOpsQueryStat> items, long total, int page, int size) {}

    @Operation(
            operationId = "searchOpsQueryReport",
            summary = "查询报表（zeroOnly=true 为零结果报表）",
            description = "from / to 为业务日（America/Los_Angeles），最长 92 天。零结果指减词重试后仍无结果；只统计无筛选的关键词首屏，疑似个人信息的词不入库。")
    @GetMapping("/query-report")
    SearchOpsQueryReport queryReport(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "true") boolean zeroOnly,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        PageResult<QueryStatView> r = ops.queryReport(from, to, zeroOnly, new PageQuery(page, size));
        return new SearchOpsQueryReport(
                r.items().stream().map(SearchOpsQueryStat::of).toList(), r.total(), r.page(), r.size());
    }

    record SearchOpsStatus(
            String breakerState,
            boolean forcedDegraded,
            boolean indexAvailable,
            long sitemapActive,
            long sitemapRetired,
            boolean sitemapPublished) {}

    @Operation(operationId = "searchOpsStatus", summary = "运行状态：熔断、强制降级开关、索引可用性、sitemap")
    @GetMapping("/status")
    SearchOpsStatus status() {
        SearchOpsAdminApi.OpsStatusView v = ops.status();
        return new SearchOpsStatus(
                v.breakerState(),
                v.forcedDegraded(),
                v.indexAvailable(),
                v.sitemapActive(),
                v.sitemapRetired(),
                v.sitemapPublished());
    }

    @Operation(operationId = "searchOpsRegenerateSitemap", summary = "立即重新生成 sitemap（平时每 15 分钟）")
    @PostMapping("/sitemap/regenerate")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void regenerateSitemap(HttpServletRequest http) {
        ops.regenerateSitemap();
        audit(http, "search:ops:sitemap-regenerate", "sitemap");
    }

    // ---------- 公共 ----------

    private static long operator(HttpServletRequest http) {
        return Auth.admin(http).accountId();
    }

    private static long id(String raw) {
        try {
            return Long.parseLong(raw.strip());
        } catch (NumberFormatException e) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
    }

    private void record(HttpServletRequest http, String action, long id) {
        audit(http, action, String.valueOf(id));
    }

    private void audit(HttpServletRequest http, String action, String target) {
        audit.record(new AuditApi.AuditRecordCommand(
                null, "ADMIN", operator(http), 1L, action, "SEARCH_OPS", target, Map.of(), null, http.getRemoteAddr()));
    }
}
