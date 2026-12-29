package com.yuanyuan.settlement.infrastructure;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 扣点规则 commission_rule 与清分明细 settle_entry（多商家，变更 iteration-5 #1063）。清分只追加，金额写入后不改。 */
@Mapper
public interface ClearingMapper {

    /** 支付时生效的规则，优先级 商品 > 商家 > 类目 > 平台默认；offerId、categoryId 为空时跳过对应层级。 */
    @Select("SELECT * FROM commission_rule WHERE status = 'ACTIVE' AND effective_from <= #{at}"
            + " AND (effective_to IS NULL OR effective_to > #{at})"
            + " AND ((scope_type = 'OFFER' AND scope_id = #{offerId}) OR (scope_type = 'SELLER' AND scope_id = #{sellerId})"
            + " OR (scope_type = 'CATEGORY' AND scope_id = #{categoryId}) OR (scope_type = 'PLATFORM' AND scope_id = 0))"
            + " ORDER BY FIELD(scope_type, 'OFFER', 'SELLER', 'CATEGORY', 'PLATFORM'), effective_from DESC, version DESC"
            + " LIMIT 1")
    RuleRow effectiveRule(
            @Param("sellerId") long sellerId,
            @Param("offerId") Long offerId,
            @Param("categoryId") Long categoryId,
            @Param("at") LocalDateTime at);

    /** 按层级、对象、版本倒序列出全部规则（#1064）。 */
    @Select("SELECT * FROM commission_rule"
            + " ORDER BY FIELD(scope_type, 'PLATFORM', 'CATEGORY', 'SELLER', 'OFFER'), scope_id, version DESC")
    List<RuleRow> rules();

    @Select("SELECT * FROM commission_rule WHERE id = #{id} FOR UPDATE")
    RuleRow lockRule(@Param("id") long id);

    @Select(
            "SELECT COALESCE(MAX(version), 0) FROM commission_rule WHERE scope_type = #{type} AND scope_id = #{scopeId} FOR UPDATE")
    int maxRuleVersion(@Param("type") String scopeType, @Param("scopeId") long scopeId);

    @Insert(
            "INSERT INTO commission_rule (id, scope_type, scope_id, rate, min_fee, include_freight, effective_from, version,"
                    + " status, created_by, created_at) VALUES (#{r.id}, #{r.scopeType}, #{r.scopeId}, #{r.rate}, #{r.minFee},"
                    + " #{r.includeFreight}, #{r.effectiveFrom}, #{r.version}, 'ACTIVE', #{r.createdBy}, #{r.createdAt})")
    int insertRule(@Param("r") RuleRow row);

    /** 新版本生效时，同一对象在它之前生效的旧版本到期。 */
    @Update("UPDATE commission_rule SET effective_to = #{from} WHERE scope_type = #{type} AND scope_id = #{scopeId}"
            + " AND status = 'ACTIVE' AND id <> #{id} AND effective_from <= #{from}"
            + " AND (effective_to IS NULL OR effective_to > #{from})")
    int endRulesBefore(
            @Param("type") String scopeType,
            @Param("scopeId") long scopeId,
            @Param("id") long id,
            @Param("from") LocalDateTime from);

    @Update("UPDATE commission_rule SET effective_to = NULL WHERE scope_type = #{type} AND scope_id = #{scopeId}"
            + " AND status = 'ACTIVE' AND effective_to = #{at}")
    int reopenRulesEndedAt(
            @Param("type") String scopeType, @Param("scopeId") long scopeId, @Param("at") LocalDateTime at);

    /** 停用：已生效的到此为止（之前付款、事件晚到的订单仍按它算），未生效的作废。 */
    @Update("UPDATE commission_rule SET status = IF(effective_from > #{now}, 'RETIRED', status),"
            + " effective_to = IF(effective_from > #{now}, effective_to, #{now}) WHERE id = #{id}")
    int retireRule(@Param("id") long id, @Param("now") LocalDateTime now);

    @Insert("INSERT INTO settle_entry (id, entry_no, seller_id, order_no, parent_order_no, item_id, entry_type, biz_no,"
            + " source_event_id, seller_income, platform_subsidy, commission, other_fee, seller_amount, commission_rate,"
            + " commission_rule_id, commission_rule_version, currency, status, settle_at, version, created_at, updated_at)"
            + " VALUES (#{r.id}, #{r.entryNo}, #{r.sellerId}, #{r.orderNo}, #{r.parentOrderNo}, #{r.itemId}, #{r.entryType},"
            + " #{r.bizNo}, #{r.sourceEventId}, #{r.sellerIncome}, #{r.platformSubsidy}, #{r.commission}, #{r.otherFee},"
            + " #{r.sellerAmount}, #{r.commissionRate}, #{r.commissionRuleId}, #{r.commissionRuleVersion}, #{r.currency},"
            + " #{r.status}, #{r.settleAt}, 0, #{r.createdAt}, #{r.createdAt})")
    int insertEntry(@Param("r") EntryRow row);

    @Select("SELECT * FROM settle_entry WHERE order_no = #{orderNo} ORDER BY id")
    List<EntryRow> entriesOfOrder(@Param("orderNo") String orderNo);

    @Select("SELECT MAX(settle_at) FROM settle_entry WHERE order_no = #{orderNo}")
    LocalDateTime settleAtOfOrder(@Param("orderNo") String orderNo);

    /** 签收后给该子单还没有放款时点的清分定下时点。 */
    @Update("UPDATE settle_entry SET settle_at = #{settleAt}, version = version + 1, updated_at = #{now}"
            + " WHERE order_no = #{orderNo} AND settle_at IS NULL")
    int schedule(
            @Param("orderNo") String orderNo,
            @Param("settleAt") LocalDateTime settleAt,
            @Param("now") LocalDateTime now);

    String MARKETPLACE_ENTRIES = " FROM settle_entry e JOIN ledger_revenue_recognition l ON l.order_no = e.order_no"
            + " AND l.cooperation_mode = 'MARKETPLACE'";

    /** 平台入驻商家一段时间的收入（#1073）；调账不关联订单，不在内。 */
    @Select("SELECT e.seller_id, e.currency,"
            + " SUM(IF(e.entry_type = 'SALE', e.seller_income, 0)) AS sales,"
            + " -SUM(IF(e.entry_type IN ('REFUND', 'DISPUTE'), e.seller_income, 0)) AS refunds,"
            + " SUM(e.commission + IF(e.entry_type = 'FEE', e.other_fee, 0)) AS platform_fees,"
            + " COUNT(DISTINCT IF(e.entry_type = 'SALE', e.order_no, NULL)) AS orders"
            + MARKETPLACE_ENTRIES
            + " WHERE e.created_at >= #{from} AND e.created_at < #{to}"
            + " GROUP BY e.seller_id, e.currency ORDER BY e.seller_id")
    List<IncomeRow> income(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    /** 这段时间里退完全部金额的子单数，按商家。 */
    @Select("SELECT t.seller_id, COUNT(*) AS orders FROM (SELECT e.seller_id, e.order_no" + MARKETPLACE_ENTRIES
            + " WHERE e.created_at < #{to} AND e.entry_type IN ('SALE', 'REFUND', 'DISPUTE')"
            + " AND e.order_no IN (SELECT r.order_no FROM settle_entry r WHERE r.entry_type IN ('REFUND', 'DISPUTE')"
            + " AND r.created_at >= #{from} AND r.created_at < #{to})"
            + " GROUP BY e.seller_id, e.order_no HAVING SUM(e.seller_income) = 0) t GROUP BY t.seller_id")
    List<IncomeRow> fullyRefunded(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    class IncomeRow {
        public Long sellerId;
        public String currency;
        public BigDecimal sales;
        public BigDecimal refunds;
        public BigDecimal platformFees;
        public Long orders;
    }

    class RuleRow {
        public Long id;
        public String scopeType;
        public Long scopeId;
        public BigDecimal rate;
        public BigDecimal minFee;
        public Boolean includeFreight;
        public Integer version;
        public LocalDateTime effectiveFrom;
        public LocalDateTime effectiveTo;
        public String status;
        public Long createdBy;
        public LocalDateTime createdAt;
    }

    class EntryRow {
        public Long id;
        public String entryNo;
        public Long sellerId;
        public String orderNo;
        public String parentOrderNo;
        public Long itemId;
        public String entryType;
        public String bizNo;
        public String sourceEventId;
        public BigDecimal sellerIncome;
        public BigDecimal platformSubsidy;
        public BigDecimal commission;
        public BigDecimal otherFee;
        public BigDecimal sellerAmount;
        public BigDecimal commissionRate;
        public Long commissionRuleId;
        public Integer commissionRuleVersion;
        public String currency;
        public String status;
        public LocalDateTime settleAt;
        public LocalDateTime createdAt;
    }
}
