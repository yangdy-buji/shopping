package com.yuanyuan.user.infrastructure;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 买家生命周期（customer_lifecycle）。先 INSERT IGNORE 建 NEW 行再条件更新，避免间隙锁死锁。 */
@Mapper
public interface CustomerLifecycleMapper {

    @Insert("INSERT IGNORE INTO customer_lifecycle (user_id, stage, paid_order_count, stage_changed_at, version,"
            + " updated_at) VALUES (#{userId}, 'NEW', 0, #{now}, 0, #{now})")
    int ensure(@Param("userId") long userId, @Param("now") LocalDateTime now);

    /**
     * 付款：NEW / DORMANT 转 ACTIVE；首单时间只写一次；last_paid_at 与 paid_order_count 只增不减（乱序取较大值）。
     */
    @Update("UPDATE customer_lifecycle SET"
            + " stage_changed_at = IF(stage <> 'ACTIVE', #{now}, stage_changed_at),"
            + " stage = 'ACTIVE',"
            + " first_order_no = IF(first_paid_at IS NULL, #{orderNo}, first_order_no),"
            + " first_by_identity = IF(first_paid_at IS NULL, #{firstByIdentity}, first_by_identity),"
            + " first_paid_at = IF(first_paid_at IS NULL OR first_paid_at > #{paidAt}, #{paidAt}, first_paid_at),"
            + " last_paid_at = IF(last_paid_at IS NULL OR last_paid_at < #{paidAt}, #{paidAt}, last_paid_at),"
            + " paid_order_count = GREATEST(paid_order_count, #{count}),"
            + " version = version + 1, updated_at = #{now}"
            + " WHERE user_id = #{userId}")
    int paid(
            @Param("userId") long userId,
            @Param("orderNo") String parentOrderNo,
            @Param("firstByIdentity") boolean firstByIdentity,
            @Param("paidAt") LocalDateTime paidAt,
            @Param("count") int paidOrderCount,
            @Param("now") LocalDateTime now);

    @Select("<script>SELECT user_id, stage, first_paid_at, last_paid_at, paid_order_count FROM customer_lifecycle"
            + " WHERE user_id IN <foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</script>")
    List<CustomerLifecycleRow> find(@Param("ids") Collection<Long> userIds);
}
