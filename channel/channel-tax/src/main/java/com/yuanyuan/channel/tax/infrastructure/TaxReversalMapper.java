package com.yuanyuan.channel.tax.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/** 税务冲回。先 INSERT IGNORE 建 PENDING 行（按 refund_no 唯一），冲回成功后条件更新为 COMPLETED。 */
@Mapper
public interface TaxReversalMapper extends BaseMapper<TaxReversalRow> {

    @Insert(
            "INSERT IGNORE INTO tax_reversal (id, refund_no, order_no, tax_transaction_id, mode, status, taxable_amount,"
                    + " tax_amount, currency, version, created_at, updated_at) VALUES (#{id}, #{refundNo}, #{orderNo}, #{txnRowId},"
                    + " #{mode}, 'PENDING', #{taxable}, #{tax}, #{currency}, 0, #{now}, #{now})")
    int insertPending(
            @Param("id") long id,
            @Param("refundNo") String refundNo,
            @Param("orderNo") String orderNo,
            @Param("txnRowId") long txnRowId,
            @Param("mode") String mode,
            @Param("taxable") BigDecimal taxable,
            @Param("tax") BigDecimal tax,
            @Param("currency") String currency,
            @Param("now") LocalDateTime now);

    /** 完成时写入实际冲回的交易：PENDING 行在先前冲原交易被拒后，可能改冲改地址重新提交的新交易。 */
    @Update("UPDATE tax_reversal SET status = 'COMPLETED', tax_transaction_id = #{taxTransactionId},"
            + " provider_reversal_id = #{reversalId}, version = version + 1,"
            + " updated_at = #{now} WHERE id = #{id} AND status = 'PENDING' AND version = #{version}")
    int markCompleted(
            @Param("id") long id,
            @Param("version") int version,
            @Param("taxTransactionId") long taxTransactionId,
            @Param("reversalId") String reversalId,
            @Param("now") LocalDateTime now);
}
