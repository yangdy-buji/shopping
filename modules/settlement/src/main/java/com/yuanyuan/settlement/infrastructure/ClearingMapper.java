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

    /** 签收后给该子单还没有放款时点的清分定下时点。 */
    @Update("UPDATE settle_entry SET settle_at = #{settleAt}, version = version + 1, updated_at = #{now}"
            + " WHERE order_no = #{orderNo} AND settle_at IS NULL")
    int schedule(
            @Param("orderNo") String orderNo,
            @Param("settleAt") LocalDateTime settleAt,
            @Param("now") LocalDateTime now);

    class RuleRow {
        public Long id;
        public String scopeType;
        public Long scopeId;
        public BigDecimal rate;
        public BigDecimal minFee;
        public Boolean includeFreight;
        public Integer version;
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
