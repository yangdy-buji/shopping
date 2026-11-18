package com.yuanyuan.channel.payment.infrastructure;

import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 渠道对象 → 连接（平台 SPI 计划 M5，表 payment_connection_binding）。同一对象只记第一次（INSERT IGNORE），之后不改：
 * 退款、拒付、查询按它回到原收款连接。
 */
@Mapper
public interface PaymentConnectionBindingMapper {

    @Insert(
            "INSERT IGNORE INTO payment_connection_binding (id, provider, object_type, object_id, connection_id, biz_code,"
                    + " created_at) VALUES (#{id}, #{provider}, #{type}, #{objectId}, #{connectionId}, #{bizCode}, #{now})")
    int insertIgnore(
            @Param("id") long id,
            @Param("provider") String provider,
            @Param("type") String objectType,
            @Param("objectId") String objectId,
            @Param("connectionId") String connectionId,
            @Param("bizCode") String bizCode,
            @Param("now") LocalDateTime now);

    @Select(
            "SELECT connection_id FROM payment_connection_binding WHERE provider = #{provider} AND object_type = #{type}"
                    + " AND object_id = #{objectId}")
    String find(
            @Param("provider") String provider, @Param("type") String objectType, @Param("objectId") String objectId);
}
