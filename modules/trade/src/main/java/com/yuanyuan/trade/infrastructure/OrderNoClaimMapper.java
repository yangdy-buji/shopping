package com.yuanyuan.trade.infrastructure;

import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface OrderNoClaimMapper {

    /** 占用单号：成功返回 1，已被占用返回 0（不抛异常，调用方所在事务可继续）。 */
    @Insert("INSERT IGNORE INTO order_no_claim (order_no, created_at) VALUES (#{no}, #{now})")
    int claim(@Param("no") String orderNo, @Param("now") LocalDateTime now);
}
