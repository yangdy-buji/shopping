package com.yuanyuan.trade.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 税务冲回待办的登记与条件更新（只动 PENDING 行，影响 0 行即已被并发处理）。 */
@Mapper
public interface TaxReversePendingMapper extends BaseMapper<TaxReversePendingRow> {

    /** 登记（事件重复投递幂等：ref_no 唯一）。 */
    @Insert("INSERT IGNORE INTO order_tax_reverse_pending (id, order_no, ref_no, lines_json, status, attempts,"
            + " created_at, updated_at) VALUES (#{r.id}, #{r.orderNo}, #{r.refNo}, #{r.linesJson}, 'PENDING', 0,"
            + " #{r.createdAt}, #{r.updatedAt})")
    int defer(@Param("r") TaxReversePendingRow row);

    @Select("SELECT * FROM order_tax_reverse_pending WHERE order_no = #{orderNo} AND status = 'PENDING' ORDER BY id")
    List<TaxReversePendingRow> pendingOf(@Param("orderNo") String orderNo);

    /** 补算已提交但冲回还没补发的子单（两张表都属于 trade）。 */
    @Select("SELECT DISTINCT p.order_no FROM order_tax_reverse_pending p JOIN order_tax_recalc r"
            + " ON r.order_no = p.order_no WHERE p.status = 'PENDING' AND r.status = 'COMMITTED'"
            + " ORDER BY p.order_no LIMIT #{limit}")
    List<String> ordersReadyToFlush(@Param("limit") int limit);

    @Update("UPDATE order_tax_reverse_pending SET status = 'DONE', attempts = attempts + 1, last_error = NULL,"
            + " updated_at = #{now} WHERE id = #{id} AND status = 'PENDING'")
    int markDone(@Param("id") long id, @Param("now") LocalDateTime now);

    @Update("UPDATE order_tax_reverse_pending SET status = #{status}, attempts = attempts + 1, last_error = #{error},"
            + " updated_at = #{now} WHERE id = #{id} AND status = 'PENDING'")
    int markAttemptFailed(
            @Param("id") long id,
            @Param("status") String status,
            @Param("error") String error,
            @Param("now") LocalDateTime now);
}
