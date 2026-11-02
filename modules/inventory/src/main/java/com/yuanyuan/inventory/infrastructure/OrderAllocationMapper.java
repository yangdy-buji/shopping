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

    @Update("""
            UPDATE order_allocation SET status = #{to}, shipped_quantity = #{shipped}, released_quantity = #{released},
            version = version + 1, updated_at = #{now} WHERE id = #{id} AND status = #{from} AND version = #{version}
            """)
    int transition(
            @Param("id") long id,
            @Param("from") String from,
            @Param("version") int version,
            @Param("to") String to,
            @Param("shipped") BigDecimal shipped,
            @Param("released") BigDecimal released,
            @Param("now") LocalDateTime now);

    /** 改派转入已有分配行（同一行改派回原仓等）：数量追加并置为新状态。 */
    @Update("""
            UPDATE order_allocation SET quantity = quantity + #{qty}, status = #{to}, version = version + 1,
            updated_at = #{now} WHERE id = #{id} AND version = #{version}
            """)
    int addQuantity(
            @Param("id") long id,
            @Param("version") int version,
            @Param("qty") BigDecimal qty,
            @Param("to") String to,
            @Param("now") LocalDateTime now);
}
