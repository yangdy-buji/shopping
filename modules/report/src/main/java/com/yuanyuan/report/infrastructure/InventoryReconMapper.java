package com.yuanyuan.report.infrastructure;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 报表模块自有表 inventory_recon_diff（库存每日对账差异，变更 iteration-4 #383）。 */
@Mapper
public interface InventoryReconMapper {

    @Delete("DELETE FROM inventory_recon_diff WHERE business_day = #{day} AND status = 'OPEN'")
    int deleteOpen(@Param("day") LocalDate day);

    @Insert(
            "INSERT IGNORE INTO inventory_recon_diff (id, business_day, check_type, offer_id, warehouse_id, expected, actual,"
                    + " detail, confirmed, status, created_at, updated_at) VALUES (#{id}, #{day}, #{type}, #{offerId}, #{warehouseId},"
                    + " #{expected}, #{actual}, #{detail}, #{confirmed}, 'OPEN', #{now}, #{now})")
    int insert(
            @Param("id") long id,
            @Param("day") LocalDate day,
            @Param("type") String type,
            @Param("offerId") long offerId,
            @Param("warehouseId") long warehouseId,
            @Param("expected") BigDecimal expected,
            @Param("actual") BigDecimal actual,
            @Param("detail") String detail,
            @Param("confirmed") boolean confirmed,
            @Param("now") LocalDateTime now);

    /** 早于某业务日、仍为 OPEN 的差异（id 与差异键），供“当前快照已不再出现”的自动关闭（变更 iteration-5 #723）。 */
    @Select("SELECT id, CONCAT(check_type, ':', offer_id, ':', warehouse_id) AS diffKey FROM inventory_recon_diff"
            + " WHERE business_day < #{day} AND status = 'OPEN' ORDER BY id")
    List<OpenKeyRow> openBefore(@Param("day") LocalDate day);

    /** 只改仍为 OPEN 的行（条件更新）。 */
    @Update(
            "UPDATE inventory_recon_diff SET status = 'RESOLVED', updated_at = #{now} WHERE id = #{id} AND status = 'OPEN'")
    int resolveIfOpen(@Param("id") long id, @Param("now") LocalDateTime now);

    class OpenKeyRow {
        public long id;
        public String diffKey;
    }

    /** 某业务日出现过的差异键（check_type:offer:warehouse）。 */
    @Select(
            "SELECT CONCAT(check_type, ':', offer_id, ':', warehouse_id) FROM inventory_recon_diff WHERE business_day = #{day}")
    List<String> keysOf(@Param("day") LocalDate day);

    @Select(
            "SELECT check_type AS checkType, offer_id AS offerId, warehouse_id AS warehouseId, expected, actual, detail,"
                    + " confirmed, status FROM inventory_recon_diff WHERE business_day = #{day} ORDER BY check_type, offer_id,"
                    + " warehouse_id LIMIT 500")
    List<Map<String, Object>> of(@Param("day") LocalDate day);

    /** 未处置且已确认的差异数（工作台待办）。 */
    @Select("SELECT COUNT(*) FROM inventory_recon_diff WHERE status = 'OPEN' AND confirmed = 1")
    long openConfirmed();
}
