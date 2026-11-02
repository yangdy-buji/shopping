package com.yuanyuan.user.infrastructure;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 买家生命周期（customer_lifecycle）。 */
@Mapper
public interface CustomerLifecycleMapper {

    /**
     * 付款（单条 upsert，避免同一买家多张子单的 OrderPaid 并发时 INSERT IGNORE + UPDATE 互相持有共享锁而死锁）：无行则建 ACTIVE 行；
     * 有行则 NEW / DORMANT 转 ACTIVE；首单时间取较早者；last_paid_at 与 paid_order_count 只增不减（乱序取较大值）。
     */
    @Insert(
            "INSERT INTO customer_lifecycle (user_id, stage, first_paid_at, first_order_no, first_by_identity, last_paid_at,"
                    + " paid_order_count, stage_changed_at, version, updated_at) VALUES (#{userId}, 'ACTIVE', #{paidAt}, #{orderNo},"
                    + " #{firstByIdentity}, #{paidAt}, #{count}, #{now}, 0, #{now})"
                    + " ON DUPLICATE KEY UPDATE"
                    + " stage_changed_at = IF(stage <> 'ACTIVE', VALUES(stage_changed_at), stage_changed_at),"
                    + " stage = 'ACTIVE',"
                    + " first_order_no = IF(first_paid_at IS NULL OR first_paid_at > VALUES(first_paid_at), VALUES(first_order_no), first_order_no),"
                    + " first_by_identity = IF(first_paid_at IS NULL OR first_paid_at > VALUES(first_paid_at), VALUES(first_by_identity), first_by_identity),"
                    + " first_paid_at = IF(first_paid_at IS NULL OR first_paid_at > VALUES(first_paid_at), VALUES(first_paid_at), first_paid_at),"
                    + " last_paid_at = IF(last_paid_at IS NULL OR last_paid_at < VALUES(last_paid_at), VALUES(last_paid_at), last_paid_at),"
                    + " paid_order_count = GREATEST(paid_order_count, VALUES(paid_order_count)),"
                    + " version = version + 1, updated_at = VALUES(updated_at)")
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
