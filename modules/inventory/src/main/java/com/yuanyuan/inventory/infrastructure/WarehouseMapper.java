package com.yuanyuan.inventory.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface WarehouseMapper extends BaseMapper<WarehouseRow> {

    /** 商家的默认仓（启用中、未删除）：有平台运营的优先；第三方商家只有自己运营的仓。 */
    @Select("""
            SELECT * FROM warehouse WHERE seller_id = #{sellerId} AND is_default = 1
            AND status = 'ACTIVE' AND deleted = 0 ORDER BY operator_type = 'PLATFORM' DESC LIMIT 1
            """)
    WarehouseRow findDefault(@Param("sellerId") long sellerId);

    @Select("""
            SELECT area_type, area_code, excluded FROM warehouse_service_area WHERE warehouse_id = #{warehouseId}
            ORDER BY area_type, area_code
            """)
    List<ServiceAreaRow> serviceAreas(@Param("warehouseId") long warehouseId);

    /** 商家名下未删除的全部仓库（选仓候选、仓库列表）。 */
    @Select("SELECT * FROM warehouse WHERE seller_id = #{sellerId} AND deleted = 0 ORDER BY priority, code")
    List<WarehouseRow> ofSeller(@Param("sellerId") long sellerId);

    @Select("SELECT * FROM warehouse WHERE seller_id = #{sellerId} AND code = #{code} AND deleted = 0")
    WarehouseRow byCode(@Param("sellerId") long sellerId, @Param("code") String code);

    /** 修改主数据（乐观锁）；code、seller_id 不可改。 */
    @Update("""
            UPDATE warehouse SET name = #{w.name}, type = #{w.type}, operator_type = #{w.operatorType},
            country = #{w.country}, state = #{w.state}, city = #{w.city}, district = #{w.district},
            region_code = #{w.regionCode}, postal_code = #{w.postalCode},
            address_line1 = #{w.addressLine1}, address_line2 = #{w.addressLine2}, timezone = #{w.timezone},
            cutoff_time = #{w.cutoffTime}, handling_days = #{w.handlingDays}, capabilities = #{w.capabilities},
            priority = #{w.priority}, is_default = #{w.isDefault}, version = version + 1, updated_at = #{w.updatedAt}
            WHERE id = #{w.id} AND version = #{expectedVersion} AND deleted = 0
            """)
    int updateGuarded(@Param("w") WarehouseRow w, @Param("expectedVersion") int expectedVersion);

    @Update("""
            UPDATE warehouse SET status = #{status}, version = version + 1, updated_at = #{now}
            WHERE id = #{id} AND version = #{version}
            """)
    int changeStatus(
            @Param("id") long id,
            @Param("version") int version,
            @Param("status") String status,
            @Param("now") LocalDateTime now);

    /** 取消同一商家、同一运营方的其他默认仓。 */
    @Update("""
            UPDATE warehouse SET is_default = 0, version = version + 1, updated_at = #{now} WHERE seller_id = #{sellerId}
            AND operator_type = #{operatorType} AND is_default = 1 AND id <> #{exceptId}
            """)
    int clearOtherDefaults(
            @Param("sellerId") long sellerId,
            @Param("operatorType") String operatorType,
            @Param("exceptId") long exceptId,
            @Param("now") LocalDateTime now);

    @Select("""
            SELECT COUNT(*) FROM warehouse WHERE seller_id = #{sellerId} AND operator_type = #{operatorType}
            AND is_default = 1 AND deleted = 0
            """)
    long countDefaults(@Param("sellerId") long sellerId, @Param("operatorType") String operatorType);

    class ServiceAreaRow {
        public String areaType;
        public String areaCode;
        public Boolean excluded;
    }
}
