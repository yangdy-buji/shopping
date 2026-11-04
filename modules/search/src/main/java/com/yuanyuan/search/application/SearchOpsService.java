package com.yuanyuan.search.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.search.api.SearchError;
import com.yuanyuan.search.api.SearchIndexAdminApi;
import com.yuanyuan.search.api.SearchOpsAdminApi;
import com.yuanyuan.search.api.TermAction;
import com.yuanyuan.search.application.SearchCatalogSource.ProductForIndex;
import com.yuanyuan.search.domain.SearchTerms;
import com.yuanyuan.search.domain.SynonymTerms;
import com.yuanyuan.search.domain.TermRuleSet.Rule;
import com.yuanyuan.search.infrastructure.HotSearchTermMapper;
import com.yuanyuan.search.infrastructure.HotSearchTermRow;
import com.yuanyuan.search.infrastructure.ItemIndexStore;
import com.yuanyuan.search.infrastructure.OpenSearchBreaker;
import com.yuanyuan.search.infrastructure.SearchQueryStatMapper;
import com.yuanyuan.search.infrastructure.SearchSuggestTermMapper;
import com.yuanyuan.search.infrastructure.SearchSuggestTermRow;
import com.yuanyuan.search.infrastructure.SearchSynonymMapper;
import com.yuanyuan.search.infrastructure.SearchSynonymRow;
import com.yuanyuan.search.infrastructure.SearchTermRuleMapper;
import com.yuanyuan.search.infrastructure.SearchTermRuleRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 搜索运营后台（管理后台 #4）。保存即写库（单语句，无跨表事务）；干预规则与隐藏词保存后失效本实例缓存，其他实例最迟 60 秒。
 * 同义词要等下次建索引（立即生效走 {@link #applySynonyms}），联想词等下次同步（5 分钟内）。
 */
@Service
class SearchOpsService implements SearchOpsAdminApi {

    static final String ACTIVE = "ACTIVE";
    static final String OFFLINE = "OFFLINE";
    static final String MANUAL = "MANUAL";
    static final String STAT = "STAT";
    static final Set<String> STATUSES = Set.of(ACTIVE, OFFLINE);
    static final Set<String> SUGGEST_ACTIONS = Set.of("ADD", "HIDE");
    static final Set<String> BOOST_FIELDS = Set.of("brand_id", "category_ids", "tags", "family_id", "product_id");
    static final int MAX_RULE_PRODUCTS = 20;
    static final long MAX_REPORT_DAYS = 92;
    private static final BigDecimal MAX_BOOST = BigDecimal.TEN;

    private final SearchSynonymMapper synonyms;
    private final SearchTermRuleMapper rules;
    private final HotSearchTermMapper hot;
    private final SearchSuggestTermMapper suggestTerms;
    private final SearchQueryStatMapper stats;
    private final SearchCatalogSource source;
    private final TermRuleCache ruleCache;
    private final SuggestService suggest;
    private final SearchIndexAdminApi index;
    private final SuggestTermSync suggestSync;
    private final SitemapService sitemap;
    private final OpenSearchBreaker breaker;
    private final ItemIndexStore store;
    private final FeatureFlags flags;
    private final Clock clock;
    private final JsonMapper json = JsonMapper.builder().build();

    SearchOpsService(
            SearchSynonymMapper synonyms,
            SearchTermRuleMapper rules,
            HotSearchTermMapper hot,
            SearchSuggestTermMapper suggestTerms,
            SearchQueryStatMapper stats,
            SearchCatalogSource source,
            TermRuleCache ruleCache,
            SuggestService suggest,
            SearchIndexAdminApi index,
            SuggestTermSync suggestSync,
            SitemapService sitemap,
            OpenSearchBreaker breaker,
            ItemIndexStore store,
            FeatureFlags flags,
            Clock clock) {
        this.synonyms = synonyms;
        this.rules = rules;
        this.hot = hot;
        this.suggestTerms = suggestTerms;
        this.stats = stats;
        this.source = source;
        this.ruleCache = ruleCache;
        this.suggest = suggest;
        this.index = index;
        this.suggestSync = suggestSync;
        this.sitemap = sitemap;
        this.breaker = breaker;
        this.store = store;
        this.flags = flags;
        this.clock = clock;
    }

    // ---------- 同义词 ----------

    @Override
    public List<SynonymView> listSynonyms() {
        return synonyms
                .selectList(new QueryWrapper<SearchSynonymRow>()
                        .orderByDesc("updated_at")
                        .last("LIMIT 1000"))
                .stream()
                .map(SearchOpsService::view)
                .toList();
    }

    @Override
    public SynonymView saveSynonym(SaveSynonymCommand c) {
        String terms = SynonymTerms.canonical(c.terms())
                .orElseThrow(() -> new BizException(SearchError.SEARCH_SYNONYM_INVALID));
        String status = status(c.status());
        LocalDateTime now = now();
        try {
            if (c.id() == null) {
                SearchSynonymRow row = new SearchSynonymRow();
                row.terms = terms;
                row.status = status;
                row.version = 0;
                row.updatedBy = c.operatorId();
                row.createdAt = now;
                row.updatedAt = now;
                synonyms.insert(row);
                return view(row);
            }
            int n = synonyms.update(
                    null,
                    new UpdateWrapper<SearchSynonymRow>()
                            .eq("id", c.id())
                            .eq("version", version(c.version()))
                            .set("terms", terms)
                            .set("status", status)
                            .set("updated_by", c.operatorId())
                            .set("updated_at", now)
                            .setSql("version = version + 1"));
            requireUpdated(n);
        } catch (DuplicateKeyException e) {
            throw new BizException(SearchError.SEARCH_OPS_DUPLICATE);
        }
        return view(synonyms.selectById(c.id()));
    }

    private static SynonymView view(SearchSynonymRow r) {
        return new SynonymView(r.id, r.terms, r.status, r.version, instant(r.updatedAt));
    }

    @Override
    public String applySynonyms() {
        return index.rebuildIndex();
    }

    // ---------- 搜索词干预 ----------

    @Override
    public List<TermRuleView> listTermRules(String query) {
        String q = SearchTerms.normalize(query);
        return rules
                .selectList(new QueryWrapper<SearchTermRuleRow>()
                        .eq(!q.isEmpty(), "query", q)
                        .orderByDesc("updated_at")
                        .last("LIMIT 1000"))
                .stream()
                .map(this::view)
                .toList();
    }

    @Override
    public TermRuleView saveTermRule(SaveTermRuleCommand c) {
        String query = SearchTerms.normalize(c.query());
        if (query.isEmpty() || c.action() == null) {
            throw new BizException(SearchError.SEARCH_RULE_INVALID);
        }
        if (c.startAt() != null && c.endAt() != null && !c.endAt().isAfter(c.startAt())) {
            throw new BizException(SearchError.SEARCH_RULE_INVALID);
        }
        String payload = payload(c);
        String status = status(c.status());
        if (ACTIVE.equals(status) && duplicateActive(query, c.action(), c.id())) {
            throw new BizException(SearchError.SEARCH_OPS_DUPLICATE);
        }
        LocalDateTime now = now();
        long id;
        if (c.id() == null) {
            SearchTermRuleRow row = new SearchTermRuleRow();
            row.query = query;
            row.action = c.action().name();
            row.payload = payload;
            row.startAt = local(c.startAt());
            row.endAt = local(c.endAt());
            row.status = status;
            row.version = 0;
            row.updatedBy = c.operatorId();
            row.createdAt = now;
            row.updatedAt = now;
            rules.insert(row);
            id = row.id;
        } else {
            int n = rules.update(
                    null,
                    new UpdateWrapper<SearchTermRuleRow>()
                            .eq("id", c.id())
                            .eq("version", version(c.version()))
                            .set("query", query)
                            .set("action", c.action().name())
                            .set("payload", payload)
                            .set("start_at", local(c.startAt()))
                            .set("end_at", local(c.endAt()))
                            .set("status", status)
                            .set("updated_by", c.operatorId())
                            .set("updated_at", now)
                            .setSql("version = version + 1"));
            requireUpdated(n);
            id = c.id();
        }
        ruleCache.invalidate();
        return view(rules.selectById(id));
    }

    private boolean duplicateActive(String query, TermAction action, Long id) {
        return rules.selectCount(new QueryWrapper<SearchTermRuleRow>()
                        .eq("query", query)
                        .eq("action", action.name())
                        .eq("status", ACTIVE)
                        .ne(id != null, "id", id))
                > 0;
    }

    /** 按动作校验并组装 payload（设计“表结构”search_term_rule）；BLOCK 把产品解析成款，隐藏按款生效。 */
    String payload(SaveTermRuleCommand c) {
        ObjectNode p = json.createObjectNode();
        switch (c.action()) {
            case PIN -> {
                if (c.productIds() == null || c.productIds().isEmpty()) {
                    throw new BizException(SearchError.SEARCH_RULE_INVALID);
                }
                writeIds(
                        p.putArray("productIds"),
                        existing(c.productIds()).stream()
                                .map(ProductForIndex::productId)
                                .toList());
            }
            case BLOCK -> {
                if (c.productIds() != null && !c.productIds().isEmpty()) {
                    List<ProductForIndex> found = existing(c.productIds());
                    writeIds(
                            p.putArray("productIds"),
                            found.stream().map(ProductForIndex::productId).toList());
                    writeIds(
                            p.putArray("familyIds"),
                            found.stream()
                                    .map(ProductForIndex::familyId)
                                    .distinct()
                                    .toList());
                }
            }
            case REDIRECT -> {
                if (!SearchTerms.isSitePath(c.url())) {
                    throw new BizException(SearchError.SEARCH_RULE_INVALID);
                }
                p.put("url", c.url());
            }
            case BOOST, BURY -> {
                boolean validFactor = c.factor() != null
                        && (c.action() == TermAction.BOOST
                                ? c.factor().compareTo(BigDecimal.ONE) > 0
                                        && c.factor().compareTo(MAX_BOOST) <= 0
                                : c.factor().signum() > 0 && c.factor().compareTo(BigDecimal.ONE) < 0);
                if (!validFactor
                        || c.field() == null
                        || !BOOST_FIELDS.contains(c.field())
                        || c.value() == null
                        || c.value().isBlank()
                        || c.value().length() > 128) {
                    throw new BizException(SearchError.SEARCH_RULE_INVALID);
                }
                p.put("field", c.field());
                p.put("value", c.value().strip());
                p.put("factor", c.factor().toPlainString());
            }
        }
        return json.writeValueAsString(p);
    }

    /** 配置的产品必须都存在（防止填错 id 后规则静默失效）；顺序与入参一致。 */
    private List<ProductForIndex> existing(List<Long> productIds) {
        List<Long> ids = productIds.stream().distinct().toList();
        if (ids.size() > MAX_RULE_PRODUCTS) {
            throw new BizException(SearchError.SEARCH_RULE_INVALID);
        }
        List<ProductForIndex> found = source.getProductsForIndex(ids);
        if (found.size() != ids.size()) {
            throw new BizException(SearchError.SEARCH_RULE_INVALID);
        }
        return found;
    }

    private static void writeIds(ArrayNode arr, List<Long> ids) {
        ids.forEach(id -> arr.add(String.valueOf(id)));
    }

    private TermRuleView view(SearchTermRuleRow r) {
        Rule rule = ruleCache.toRule(r);
        return new TermRuleView(
                r.id,
                r.query,
                rule.action(),
                rule.productIds(),
                rule.url(),
                rule.field(),
                rule.value(),
                rule.factor(),
                instant(r.startAt),
                instant(r.endAt),
                r.status,
                r.version,
                instant(r.updatedAt));
    }

    // ---------- 热搜词 ----------

    @Override
    public List<HotTermView> listHotTerms() {
        return hot
                .selectList(new QueryWrapper<HotSearchTermRow>()
                        .orderByAsc("sort")
                        .orderByAsc("id")
                        .last("LIMIT 1000"))
                .stream()
                .map(SearchOpsService::view)
                .toList();
    }

    @Override
    public HotTermView saveHotTerm(SaveHotTermCommand c) {
        String status = status(c.status());
        if (c.startAt() != null && c.endAt() != null && !c.endAt().isAfter(c.startAt())) {
            throw new BizException(SearchError.SEARCH_TERM_INVALID);
        }
        LocalDateTime now = now();
        long id;
        try {
            if (c.id() == null) {
                HotSearchTermRow row = new HotSearchTermRow();
                row.term = term(c.term());
                row.source = MANUAL;
                row.sort = c.sort();
                row.startAt = local(c.startAt());
                row.endAt = local(c.endAt());
                row.status = status;
                row.version = 0;
                row.updatedBy = c.operatorId();
                row.createdAt = now;
                row.updatedAt = now;
                hot.insert(row);
                id = row.id;
            } else {
                HotSearchTermRow existing = hot.selectById(c.id());
                if (existing == null) {
                    throw new BizException(SearchError.SEARCH_OPS_NOT_FOUND);
                }
                UpdateWrapper<HotSearchTermRow> w = new UpdateWrapper<HotSearchTermRow>()
                        .eq("id", c.id())
                        .eq("version", version(c.version()))
                        .set("status", status)
                        .set("updated_by", c.operatorId())
                        .set("updated_at", now)
                        .setSql("version = version + 1");
                // 统计合成的词：词与排序由任务决定，运营只能上下线（下线后重算不恢复）
                if (MANUAL.equals(existing.source)) {
                    w.set("term", term(c.term()))
                            .set("sort", c.sort())
                            .set("start_at", local(c.startAt()))
                            .set("end_at", local(c.endAt()));
                }
                requireUpdated(hot.update(null, w));
                id = c.id();
            }
        } catch (DuplicateKeyException e) {
            throw new BizException(SearchError.SEARCH_OPS_DUPLICATE);
        }
        suggest.invalidateHot();
        return view(hot.selectById(id));
    }

    private static HotTermView view(HotSearchTermRow r) {
        return new HotTermView(
                r.id,
                r.term,
                r.source,
                r.sort,
                instant(r.startAt),
                instant(r.endAt),
                r.status,
                r.version,
                instant(r.updatedAt));
    }

    // ---------- 联想词干预 ----------

    @Override
    public List<SuggestTermView> listSuggestTerms() {
        return suggestTerms
                .selectList(new QueryWrapper<SearchSuggestTermRow>()
                        .orderByDesc("updated_at")
                        .last("LIMIT 1000"))
                .stream()
                .map(SearchOpsService::view)
                .toList();
    }

    @Override
    public SuggestTermView saveSuggestTerm(SaveSuggestTermCommand c) {
        String term = term(c.term());
        String status = status(c.status());
        if (!SUGGEST_ACTIONS.contains(c.action()) || c.weight() < 1 || c.weight() > 1000) {
            throw new BizException(SearchError.SEARCH_TERM_INVALID);
        }
        LocalDateTime now = now();
        long id;
        try {
            if (c.id() == null) {
                SearchSuggestTermRow row = new SearchSuggestTermRow();
                row.term = term;
                row.action = c.action();
                row.targetCategoryId = c.targetCategoryId();
                row.weight = c.weight();
                row.status = status;
                row.version = 0;
                row.updatedBy = c.operatorId();
                row.createdAt = now;
                row.updatedAt = now;
                suggestTerms.insert(row);
                id = row.id;
            } else {
                requireUpdated(suggestTerms.update(
                        null,
                        new UpdateWrapper<SearchSuggestTermRow>()
                                .eq("id", c.id())
                                .eq("version", version(c.version()))
                                .set("term", term)
                                .set("action", c.action())
                                .set("target_category_id", c.targetCategoryId())
                                .set("weight", c.weight())
                                .set("status", status)
                                .set("updated_by", c.operatorId())
                                .set("updated_at", now)
                                .setSql("version = version + 1")));
                id = c.id();
            }
        } catch (DuplicateKeyException e) {
            throw new BizException(SearchError.SEARCH_OPS_DUPLICATE);
        }
        ruleCache.invalidate();
        return view(suggestTerms.selectById(id));
    }

    private static SuggestTermView view(SearchSuggestTermRow r) {
        return new SuggestTermView(
                r.id, r.term, r.action, r.targetCategoryId, r.weight, r.status, r.version, instant(r.updatedAt));
    }

    @Override
    public void syncSuggestTerms() {
        suggestSync.syncAll();
    }

    // ---------- 报表与状态 ----------

    @Override
    public PageResult<QueryStatView> queryReport(LocalDate from, LocalDate to, boolean zeroOnly, PageQuery page) {
        if (from == null || to == null || to.isBefore(from) || ChronoUnit.DAYS.between(from, to) > MAX_REPORT_DAYS) {
            throw new BizException(SearchError.SEARCH_REPORT_RANGE_INVALID);
        }
        long total = stats.reportCount(from, to, zeroOnly);
        List<QueryStatView> items = total == 0
                ? List.of()
                : stats.report(from, to, zeroOnly, page.size(), page.offset()).stream()
                        .map(a -> new QueryStatView(a.query(), a.searchCount(), a.zeroResultCount(), a.clickCount()))
                        .toList();
        return PageResult.of(items, total, page);
    }

    @Override
    public OpsStatusView status() {
        SitemapService.Summary s = sitemap.summary();
        return new OpsStatusView(
                breaker.state(),
                flags.isOn(SearchService.FORCE_DEGRADED_FLAG),
                store.healthy(),
                s.active(),
                s.retired(),
                s.published());
    }

    @Override
    public void regenerateSitemap() {
        sitemap.generate();
    }

    // ---------- 公共 ----------

    private static String term(String raw) {
        String t = SearchTerms.normalize(raw);
        if (t.isEmpty() || SearchTerms.looksSensitive(t)) {
            throw new BizException(SearchError.SEARCH_TERM_INVALID);
        }
        return t;
    }

    private static String status(String status) {
        if (status == null) {
            return ACTIVE;
        }
        if (!STATUSES.contains(status)) {
            throw new BizException(SearchError.SEARCH_TERM_INVALID);
        }
        return status;
    }

    private static int version(Integer version) {
        if (version == null) {
            throw new BizException(SearchError.SEARCH_OPS_CONFLICT);
        }
        return version;
    }

    private static void requireUpdated(int rows) {
        if (rows == 0) {
            throw new BizException(SearchError.SEARCH_OPS_CONFLICT);
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private static LocalDateTime local(Instant i) {
        return i == null ? null : LocalDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }
}
