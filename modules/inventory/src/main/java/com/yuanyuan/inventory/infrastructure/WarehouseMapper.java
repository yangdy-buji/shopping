package com.yuanyuan.inventory.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface WarehouseMapper extends BaseMapper<WarehouseRow> {

    /** 商家 PLATFORM 默认仓（启用中、未删除）。 */
    @Select("SELECT * FROM warehouse WHERE seller_id = #{sellerId} AND operator_type = 'PLATFORM' AND is_default = 1"
            + " AND status = 'ACTIVE' AND deleted = 0 LIMIT 1")
    WarehouseRow findDefault(@Param("sellerId") long sellerId);

    @Select("SELECT area_type, area_code, excluded FROM warehouse_service_area WHERE warehouse_id = #{warehouseId}"
            + " ORDER BY area_type, area_code")
    List<ServiceAreaRow> serviceAreas(@Param("warehouseId") long warehouseId);

    class ServiceAreaRow {
        public String areaType;
        public String areaCode;
        public Boolean excluded;
    }
}
