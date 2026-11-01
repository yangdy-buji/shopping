package com.yuanyuan.inventory.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/** 订单行分配。状态变更用条件更新（WHERE 当前状态 + version），影响 0 行即冲突。 */
@Mapper
public interface OrderAllocationMapper extends BaseMapper<OrderAllocationRow> {

    @Update(
            "UPDATE order_allocation SET status = #{to}, shipped_quantity = #{shipped}, released_quantity = #{released},"
                    + " version = version + 1, updated_at = #{now} WHERE id = #{id} AND status = #{from} AND version = #{version}")
    int transition(
            @Param("id") long id,
            @Param("from") String from,
            @Param("version") int version,
            @Param("to") String to,
            @Param("shipped") BigDecimal shipped,
            @Param("released") BigDecimal released,
            @Param("now") LocalDateTime now);
}
