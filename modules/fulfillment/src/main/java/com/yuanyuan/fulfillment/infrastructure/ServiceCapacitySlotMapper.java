package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/** 产能的条件更新（影响 0 行 = 已满或已关闭）；held、booked 不落负。 */
@Mapper
public interface ServiceCapacitySlotMapper extends BaseMapper<ServiceCapacitySlotRow> {

    @Update("""
            UPDATE service_capacity_slot SET held = held + 1, version = version + 1, updated_at = UTC_TIMESTAMP(3)
            WHERE id = #{id} AND status = 'OPEN' AND held + booked < capacity
            """)
    int hold(@Param("id") long id);

    @Update("""
            UPDATE service_capacity_slot SET held = held - 1, version = version + 1, updated_at = UTC_TIMESTAMP(3)
            WHERE id = #{id} AND held > 0
            """)
    int releaseHeld(@Param("id") long id);

    /** 占用转预订。 */
    @Update("""
            UPDATE service_capacity_slot SET held = held - 1, booked = booked + 1, version = version + 1,
            updated_at = UTC_TIMESTAMP(3) WHERE id = #{id} AND held > 0
            """)
    int heldToBooked(@Param("id") long id);

    /** 直接预订（签收后预约、改约）。 */
    @Update("""
            UPDATE service_capacity_slot SET booked = booked + 1, version = version + 1, updated_at = UTC_TIMESTAMP(3)
            WHERE id = #{id} AND status = 'OPEN' AND held + booked < capacity
            """)
    int book(@Param("id") long id);

    @Update("""
            UPDATE service_capacity_slot SET booked = booked - 1, version = version + 1, updated_at = UTC_TIMESTAMP(3)
            WHERE id = #{id} AND booked > 0
            """)
    int releaseBooked(@Param("id") long id);
}
