package com.yuanyuan.notification.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface OrderDigestMapper extends BaseMapper<OrderDigestRow> {

    /** 按（父单号, 子单号, 种类）幂等登记；重复投递不覆盖。 */
    @Insert(
            "INSERT INTO notification_order_digest (id, parent_order_no, order_no, kind, user_id, expected_count, payload, created_at)"
                    + " VALUES (#{id}, #{parent}, #{orderNo}, #{kind}, #{userId}, #{expected}, #{payload}, #{now})"
                    + " ON DUPLICATE KEY UPDATE id = id")
    int insertIgnore(
            @Param("id") long id,
            @Param("parent") String parentOrderNo,
            @Param("orderNo") String orderNo,
            @Param("kind") String kind,
            @Param("userId") long userId,
            @Param("expected") int expected,
            @Param("payload") String payload,
            @Param("now") LocalDateTime now);
}
