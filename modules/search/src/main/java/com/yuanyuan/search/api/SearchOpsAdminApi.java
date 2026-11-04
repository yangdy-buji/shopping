package com.yuanyuan.search.api;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 搜索运营（管理后台 #4，web-admin 调用，权限 search:ops，审计由调用方写）：同义词、搜索词干预、热搜词、联想词干预、查询报表与运行状态。
 * 所有保存都是条件更新（id + version），影响 0 行抛 SEARCH_OPS_CONFLICT；新建时 id 与 version 为空。
 */
public interface SearchOpsAdminApi {

    List<SynonymView> listSynonyms();

    SynonymView saveSynonym(SaveSynonymCommand cmd);

    /** @param query 按归一化词过滤，为空取全部 */
    List<TermRuleView> listTermRules(String query);

    TermRuleView saveTermRule(SaveTermRuleCommand cmd);

    List<HotTermView> listHotTerms();

    HotTermView saveHotTerm(SaveHotTermCommand cmd);

    List<SuggestTermView> listSuggestTerms();

    SuggestTermView saveSuggestTerm(SaveSuggestTermCommand cmd);

    /** @param zeroOnly 只看最终零结果次数大于 0 的词（零结果报表）；区间最长 92 天，按业务日（America/Los_Angeles） */
    PageResult<QueryStatView> queryReport(LocalDate from, LocalDate to, boolean zeroOnly, PageQuery page);

    OpsStatusView status();

    /** 同义词立即生效：触发全量重建（新索引用表里的同义词），返回新索引名；已有重建在进行时抛 SEARCH_REBUILD_RUNNING。 */
    String applySynonyms();

    /** 立即把干预词、热搜词、类目名同步到 suggest_term（平时 worker 每 5 分钟同步）。 */
    void syncSuggestTerms();

    /** 立即重新生成 sitemap（平时 worker 每 15 分钟生成）。 */
    void regenerateSitemap();

    record SynonymView(long id, String terms, String status, int version, Instant updatedAt) {}

    record SaveSynonymCommand(Long id, Integer version, String terms, String status, long operatorId) {}

    /**
     * @param productIds PIN、BLOCK（按款隐藏）的产品
     * @param url REDIRECT：站内路径
     * @param field BOOST、BURY：brand_id / category_ids / tags / family_id / product_id
     * @param factor BOOST &gt; 1（不超过 10）；BURY 在 0 与 1 之间
     */
    record TermRuleView(
            long id,
            String query,
            TermAction action,
            List<Long> productIds,
            String url,
            String field,
            String value,
            BigDecimal factor,
            Instant startAt,
            Instant endAt,
            String status,
            int version,
            Instant updatedAt) {}

    record SaveTermRuleCommand(
            Long id,
            Integer version,
            String query,
            TermAction action,
            List<Long> productIds,
            String url,
            String field,
            String value,
            BigDecimal factor,
            Instant startAt,
            Instant endAt,
            String status,
            long operatorId) {}

    /** @param source MANUAL / STAT；STAT 词只能上下线 */
    record HotTermView(
            long id,
            String term,
            String source,
            int sort,
            Instant startAt,
            Instant endAt,
            String status,
            int version,
            Instant updatedAt) {}

    record SaveHotTermCommand(
            Long id,
            Integer version,
            String term,
            int sort,
            Instant startAt,
            Instant endAt,
            String status,
            long operatorId) {}

    /** @param action ADD 增加联想词 / HIDE 隐藏联想词 */
    record SuggestTermView(
            long id,
            String term,
            String action,
            Long targetCategoryId,
            int weight,
            String status,
            int version,
            Instant updatedAt) {}

    record SaveSuggestTermCommand(
            Long id,
            Integer version,
            String term,
            String action,
            Long targetCategoryId,
            int weight,
            String status,
            long operatorId) {}

    record QueryStatView(String query, long searchCount, long zeroResultCount, long clickCount) {}

    /**
     * @param breakerState CLOSED / OPEN / HALF_OPEN（本实例）
     * @param forcedDegraded 功能开关 search.force-degraded
     * @param indexAvailable OpenSearch 健康检查
     * @param sitemapActive sitemap 在售款数
     * @param sitemapRetired sitemap 停产保留款数
     * @param sitemapPublished 索引文件已生成
     */
    record OpsStatusView(
            String breakerState,
            boolean forcedDegraded,
            boolean indexAvailable,
            long sitemapActive,
            long sitemapRetired,
            boolean sitemapPublished) {}
}
