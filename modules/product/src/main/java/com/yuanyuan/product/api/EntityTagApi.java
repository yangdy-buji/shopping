package com.yuanyuan.product.api;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.time.Instant;
import java.util.List;

/**
 * 商品侧实例打标（调用方 web-admin；专题“模型扩展与打标”§5、§8，变更 iteration-5 #351）。entity_tag 是事实来源，写入后物化到
 * product / offer 的 tags 与 offer.cap_flags（产品标对该产品全部 offer 生效，拒绝优先），发 EntityTagChanged 与 OfferChanged。
 * 审计由调用方与写入同一事务记录。
 */
public interface EntityTagApi {

    String PRODUCT = "PRODUCT";
    String OFFER = "OFFER";

    /** 打标；同一实体同一 code 后写覆盖前写。值未变时不产生变更。 */
    void tag(TagCommand cmd);

    void untag(UntagCommand cmd);

    /** 批量打标，逐个独立事务，单个失败不影响其他。重复执行无副作用（值未变不产生变更）。上限 500。 */
    BatchTagResult batchTag(BatchTagCommand cmd);

    List<TagView> listTags(String entityType, long entityId);

    /** 按标签查实体（code 为空列全部）。 */
    PageResult<TagView> search(String code, String entityType, PageQuery page);

    /** code 的存量实例数（定义 RETIRED 前检查）。 */
    long countByCode(String code);

    /** 设置 offer 上买家可选属性及可选值（替换）。 */
    void saveAttrOptions(long offerId, List<AttrOptionInput> options, long operatorId);

    List<TagRuleView> listRules();

    /** 新建或修改规则。 */
    long saveRule(SaveTagRuleCommand cmd);

    /** 跑一次规则打标（定时任务与手动共用），返回变更的实例数。 */
    int applyRules();

    /** @param source OPS / SYSTEM（RULE 由规则任务写入） */
    record TagCommand(
            String entityType,
            long entityId,
            String code,
            String value,
            String source,
            String sourceRef,
            Instant expireAt,
            long operatorId) {}

    record UntagCommand(String entityType, long entityId, String code, long operatorId) {}

    record BatchTagCommand(
            String batchNo,
            String entityType,
            List<Long> entityIds,
            String code,
            String value,
            Instant expireAt,
            long operatorId) {}

    /** @param failures entityId → 错误码 */
    record BatchTagResult(String batchNo, int succeeded, int failed, java.util.Map<Long, String> failures) {}

    record TagView(
            String entityType,
            long entityId,
            String code,
            String value,
            String source,
            String sourceRef,
            Instant expireAt,
            long createdBy,
            Instant updatedAt) {}

    record AttrOptionInput(String code, List<String> values, boolean required) {}

    /**
     * @param condition 条件：类目（含子类目）、品牌、合规属性（HAZMAT / LITHIUM_BATTERY / PROP65 / CHILDREN），不同种类之间取交集、同种之内取并集
     */
    record TagRuleView(
            long ruleId, String code, String value, TagRuleCondition condition, boolean enabled, int version) {}

    record TagRuleCondition(List<Long> categoryIds, List<Long> brandIds, List<String> compliance) {}

    record SaveTagRuleCommand(
            Long ruleId,
            String code,
            String value,
            TagRuleCondition condition,
            boolean enabled,
            Integer expectedVersion,
            long operatorId) {}
}
