package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface VoucherMapper extends BaseMapper<VoucherRow> {

    /** 次数与状态按 version 条件更新（影响 0 行即并发冲突）。 */
    @Update("""
            UPDATE voucher SET used_uses = #{used}, frozen_uses = #{frozen}, refunded_uses = #{refunded},
            expired_uses = #{expired}, status = #{status}, refunded_amount = #{refundedAmount},
            expired_at = #{expiredAt}, version = version + 1, updated_at = #{now}
            WHERE id = #{id} AND version = #{version}
            """)
    int saveState(
            @Param("id") long id,
            @Param("version") int version,
            @Param("used") int used,
            @Param("frozen") int frozen,
            @Param("refunded") int refunded,
            @Param("expired") int expired,
            @Param("status") String status,
            @Param("refundedAmount") BigDecimal refundedAmount,
            @Param("expiredAt") LocalDateTime expiredAt,
            @Param("now") LocalDateTime now);

    /** 到期待处理的券（valid_to 已过、未到终态），按 id 游标。 */
    @Select("""
            SELECT * FROM voucher WHERE status IN ('UNUSED', 'PARTIALLY_USED') AND valid_to < #{now} AND id > #{after}
            ORDER BY id LIMIT #{limit}
            """)
    List<VoucherRow> dueToExpire(
            @Param("now") LocalDateTime now, @Param("after") long after, @Param("limit") int limit);

    /** 到期前提醒候选：剩余未提醒、在提醒窗口内且未到期。 */
    @Select("""
            SELECT * FROM voucher WHERE status IN ('UNUSED', 'PARTIALLY_USED') AND expiry_reminded_at IS NULL
            AND valid_to >= #{now} AND valid_to < #{before} AND id > #{after} ORDER BY id LIMIT #{limit}
            """)
    List<VoucherRow> dueForReminder(
            @Param("now") LocalDateTime now,
            @Param("before") LocalDateTime before,
            @Param("after") long after,
            @Param("limit") int limit);

    @Update("UPDATE voucher SET expiry_reminded_at = #{now} WHERE id = #{id} AND expiry_reminded_at IS NULL")
    int markReminded(@Param("id") long id, @Param("now") LocalDateTime now);
}
