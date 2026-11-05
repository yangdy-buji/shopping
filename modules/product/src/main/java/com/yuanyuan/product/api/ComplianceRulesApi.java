package com.yuanyuan.product.api;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * 合规规则库与已上架商品巡检（调用方 web-admin；管理后台 #5，变更 iteration-5 #368–#373）。规则按版本整体发布：草稿 → 提交复核 → 复核人（≠ 提交人）通过即发布，
 * 同时只有一个已发布版本。发品校验与巡检都读已发布版本（30 秒快照），读不到时退回内置规则。审计由调用方与写入同一事务记录。
 */
public interface ComplianceRulesApi {

    List<RuleSetView> listRuleSets();

    RuleSetView getRuleSet(long id);

    /** 新建草稿：content 为空时复制当前已发布版本。 */
    long createDraft(RuleSetContent content, String note, long operatorId);

    void updateDraft(long id, RuleSetContent content, String note, int expectedVersion, long operatorId);

    void submit(long id, int expectedVersion, long operatorId);

    /** 复核通过并发布；旧的已发布版本置 SUPERSEDED。 */
    void approve(long id, int expectedVersion, long operatorId);

    void reject(long id, int expectedVersion, String note, long operatorId);

    PageResult<InspectionCaseView> listCases(String status, PageQuery page);

    /** 跑一轮巡检（定时任务与手动共用），返回新开或重开的案件数。 */
    int scan();

    /** 下架：offer 下架，案件 DELISTED。 */
    void delistCase(long caseId, int expectedVersion, String note, long operatorId);

    /** 驳回：内容审核置 REJECTED（改完重新过审才能上架）并下架，案件 REJECTED。 */
    void rejectCase(long caseId, int expectedVersion, String note, long operatorId);

    /** 白名单：本案命中逐条记白名单（offer + 规则 + 命中文本），案件 WHITELISTED。 */
    void whitelistCase(long caseId, int expectedVersion, String note, long operatorId);

    List<WhitelistView> listWhitelist(long offerId);

    /**
     * @param code 规则号（巡检与白名单的键）
     * @param kind PROHIBITED / PRICE / HEALTH_PHRASE / HEALTH_VERB / DISEASE（后两者同句同时命中才算功效宣称）
     * @param matchType REGEX（Java 正则，不区分大小写）/ WORD（整词，不区分大小写）
     */
    record WordRule(String code, String kind, String matchType, String pattern) {}

    /** @param flags PROP65 / HAZMAT / CHILDREN / BATTERIES（与类目 compliance_flags 取并集，含子类目） */
    record CategoryWarning(long categoryId, Set<String> flags) {}

    /** 类目配送限制默认值（产品未设置时生效，优先于类目自身的默认，含子类目）。 */
    record ShipDefault(long categoryId, ShipRestriction restriction) {}

    record RuleSetContent(
            List<WordRule> rules,
            List<String> capsAllowed,
            List<CategoryWarning> categoryWarnings,
            List<ShipDefault> shipDefaults) {}

    /** @param status DRAFT / PENDING_REVIEW / PUBLISHED / SUPERSEDED / REJECTED */
    record RuleSetView(
            long id,
            int ruleVersion,
            String status,
            RuleSetContent content,
            String note,
            long createdBy,
            Long submittedBy,
            Long reviewedBy,
            Instant publishedAt,
            int version,
            Instant createdAt) {}

    /** @param field Title / Key Features / Description / Compliance */
    record InspectionHit(String ruleCode, String kind, String field, String matched) {}

    /** @param status OPEN / DELISTED / REJECTED / WHITELISTED / CLEARED */
    record InspectionCaseView(
            long id,
            long offerId,
            long productId,
            String title,
            int ruleVersion,
            List<InspectionHit> hits,
            String status,
            String note,
            Long handledBy,
            Instant handledAt,
            int version,
            Instant createdAt) {}

    record WhitelistView(
            long offerId, String ruleCode, String matched, String reason, long createdBy, Instant createdAt) {}
}
