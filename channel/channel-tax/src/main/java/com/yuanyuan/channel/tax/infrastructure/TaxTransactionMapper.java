package com.yuanyuan.channel.tax.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/** 税务交易。先 INSERT IGNORE 建 PENDING 行（按 calculation_id 唯一），提交成功后条件更新为 COMMITTED。 */
@Mapper
public interface TaxTransactionMapper extends BaseMapper<TaxTransactionRow> {

    @Insert("INSERT IGNORE INTO tax_transaction (id, calculation_id, order_no, provider, status, currency, version,"
            + " created_at, updated_at) VALUES (#{id}, #{calculationId}, #{orderNo}, #{provider}, 'PENDING', #{currency},"
            + " 0, #{now}, #{now})")
    int insertPending(
            @Param("id") long id,
            @Param("calculationId") String calculationId,
            @Param("orderNo") String orderNo,
            @Param("provider") String provider,
            @Param("currency") String currency,
            @Param("now") LocalDateTime now);

    @Update("UPDATE tax_transaction SET status = 'COMMITTED', provider_txn_id = #{txnId}, line_items = #{lineItems},"
            + " shipping_amount = #{shippingAmount}, shipping_tax = #{shippingTax}, version = version + 1,"
            + " updated_at = #{now} WHERE id = #{id} AND status = 'PENDING' AND version = #{version}")
    int markCommitted(
            @Param("id") long id,
            @Param("version") int version,
            @Param("txnId") String txnId,
            @Param("lineItems") String lineItems,
            @Param("shippingAmount") BigDecimal shippingAmount,
            @Param("shippingTax") BigDecimal shippingTax,
            @Param("now") LocalDateTime now);

    /** 改地址整笔冲回原交易后标记 REVERSED（之后的部分冲回取最新的 COMMITTED 交易）。 */
    @Update("UPDATE tax_transaction SET status = 'REVERSED', version = version + 1, updated_at = #{now}"
            + " WHERE id = #{id} AND status = 'COMMITTED'")
    int markReversed(@Param("id") long id, @Param("now") LocalDateTime now);
}
