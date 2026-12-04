package com.yuanyuan.inventory.infrastructure;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 多仓选仓用到的表：配送区域、服务能力、运费分区、邮编所属州、日均销量、规则链与设置、选仓日志。 */
@Mapper
public interface SourcingMapper {

    // ------------------------------------------------------------ 配送区域、服务能力

    @Select({
        "<script>SELECT warehouse_id, area_type, area_code, excluded FROM warehouse_service_area WHERE warehouse_id IN",
        "<foreach collection='ids' item='i' open='(' separator=',' close=')'>#{i}</foreach></script>"
    })
    List<AreaRow> areasOf(@Param("ids") List<Long> warehouseIds);

    @Delete("DELETE FROM warehouse_service_area WHERE warehouse_id = #{warehouseId}")
    int deleteAreas(@Param("warehouseId") long warehouseId);

    @Insert("""
            INSERT INTO warehouse_service_area (id, warehouse_id, area_type, area_code, excluded, created_at)
            VALUES (#{id}, #{warehouseId}, #{type}, #{code}, #{excluded}, #{now})
            """)
    int insertArea(
            @Param("id") long id,
            @Param("warehouseId") long warehouseId,
            @Param("type") String type,
            @Param("code") String code,
            @Param("excluded") boolean excluded,
            @Param("now") LocalDateTime now);

    @Select({
        "<script>SELECT warehouse_id, service_type, provider_id, zip_prefixes, enabled FROM warehouse_service_capability",
        "WHERE warehouse_id IN <foreach collection='ids' item='i' open='(' separator=',' close=')'>#{i}</foreach>",
        "ORDER BY warehouse_id, service_type, provider_id</script>"
    })
    List<CapabilityRow> capabilitiesOf(@Param("ids") List<Long> warehouseIds);

    @Delete("DELETE FROM warehouse_service_capability WHERE warehouse_id = #{warehouseId}")
    int deleteCapabilities(@Param("warehouseId") long warehouseId);

    @Insert("""
            INSERT INTO warehouse_service_capability (id, warehouse_id, service_type, provider_id, zip_prefixes, enabled,
            created_at, updated_at) VALUES (#{id}, #{warehouseId}, #{serviceType}, #{providerId}, #{zipPrefixes},
            #{enabled}, #{now}, #{now})
            """)
    int insertCapability(
            @Param("id") long id,
            @Param("warehouseId") long warehouseId,
            @Param("serviceType") String serviceType,
            @Param("providerId") long providerId,
            @Param("zipPrefixes") String zipPrefixesJson,
            @Param("enabled") boolean enabled,
            @Param("now") LocalDateTime now);

    @Insert("""
            INSERT IGNORE INTO warehouse_return_rule (warehouse_id, accepts_returns, return_to_warehouse_id, updated_at)
            VALUES (#{warehouseId}, 1, NULL, #{now})
            """)
    int insertReturnRuleIfAbsent(@Param("warehouseId") long warehouseId, @Param("now") LocalDateTime now);

    // ------------------------------------------------------------ 分区、州、销量

    @Select("SELECT zone FROM shipping_zone WHERE origin_zip3 = #{origin} AND dest_zip3 = #{dest}")
    Integer zone(@Param("origin") String originZip3, @Param("dest") String destZip3);

    @Select("SELECT state FROM zip3_region WHERE zip3 = #{zip3}")
    String stateOfZip3(@Param("zip3") String zip3);

    @Select({
        "<script>SELECT offer_id, warehouse_id, avg_daily_30d FROM stock_velocity WHERE offer_id IN",
        "<foreach collection='offerIds' item='o' open='(' separator=',' close=')'>#{o}</foreach></script>"
    })
    List<VelocityRow> velocities(@Param("offerIds") List<Long> offerIds);

    /** 仓到省份的时效（中国站 NEAREST_PROVINCE，cn-#35）；province 为区划代码前两位。 */
    @Select({
        "<script>SELECT warehouse_id, transit_days FROM warehouse_province_transit WHERE province_code = #{province}",
        " AND warehouse_id IN",
        "<foreach collection='warehouseIds' item='w' open='(' separator=',' close=')'>#{w}</foreach></script>"
    })
    List<ProvinceTransitRow> provinceTransit(
            @Param("warehouseIds") List<Long> warehouseIds, @Param("province") String province);

    /** 一个仓的全部省份时效（后台“仓到省份时效”表，C4-2d2）。 */
    @Select("SELECT province_code, transit_days FROM warehouse_province_transit WHERE warehouse_id = #{warehouseId}"
            + " ORDER BY province_code")
    List<ProvinceTransitItemRow> provinceTransitOf(@Param("warehouseId") long warehouseId);

    @Delete("DELETE FROM warehouse_province_transit WHERE warehouse_id = #{warehouseId}")
    int deleteProvinceTransit(@Param("warehouseId") long warehouseId);

    @Insert("""
            INSERT INTO warehouse_province_transit (warehouse_id, province_code, transit_days, updated_by, updated_at)
            VALUES (#{warehouseId}, #{province}, #{days}, #{operatorId}, #{now})
            """)
    int insertProvinceTransit(
            @Param("warehouseId") long warehouseId,
            @Param("province") String province,
            @Param("days") int days,
            @Param("operatorId") long operatorId,
            @Param("now") LocalDateTime now);

    /** 近 30 天 DEDUCT 流水汇总为日均销量（committed 增量 ÷ 30），已有行覆盖。 */
    @Insert("""
            INSERT INTO stock_velocity (offer_id, warehouse_id, avg_daily_30d, updated_at)
            SELECT offer_id, warehouse_id, ROUND(SUM(delta_committed) / 30, 3), #{now} FROM stock_log
            WHERE biz_type = 'DEDUCT' AND created_at >= #{since} GROUP BY offer_id, warehouse_id
            ON DUPLICATE KEY UPDATE avg_daily_30d = VALUES(avg_daily_30d), updated_at = VALUES(updated_at)
            """)
    int refreshVelocity(@Param("since") LocalDateTime since, @Param("now") LocalDateTime now);

    /** 本轮没有扣减的 offer × 仓归零。 */
    @Update("UPDATE stock_velocity SET avg_daily_30d = 0, updated_at = #{now} WHERE updated_at < #{now}")
    int zeroStaleVelocity(@Param("now") LocalDateTime now);

    // ------------------------------------------------------------ 规则链与设置

    @Select("""
            SELECT rule_code, sort_order, enabled, params FROM sourcing_rule_config WHERE seller_id = #{sellerId}
            ORDER BY sort_order, rule_code
            """)
    List<RuleRow> rules(@Param("sellerId") long sellerId);

    @Delete("DELETE FROM sourcing_rule_config WHERE seller_id = #{sellerId}")
    int deleteRules(@Param("sellerId") long sellerId);

    @Insert("""
            INSERT INTO sourcing_rule_config (id, seller_id, rule_code, sort_order, enabled, params, version, updated_by,
            updated_at) VALUES (#{id}, #{sellerId}, #{code}, #{sortOrder}, #{enabled}, #{params}, #{version},
            #{operatorId}, #{now})
            """)
    int insertRule(
            @Param("id") long id,
            @Param("sellerId") long sellerId,
            @Param("code") String code,
            @Param("sortOrder") int sortOrder,
            @Param("enabled") boolean enabled,
            @Param("params") String paramsJson,
            @Param("version") int version,
            @Param("operatorId") long operatorId,
            @Param("now") LocalDateTime now);

    @Select("""
            SELECT seller_id, max_packages, allow_safety_stock_fallback, default_low_stock_threshold, version
            FROM sourcing_setting WHERE seller_id = #{sellerId}
            """)
    SettingRow setting(@Param("sellerId") long sellerId);

    @Select("""
            SELECT seller_id, max_packages, allow_safety_stock_fallback, default_low_stock_threshold, version
            FROM sourcing_setting WHERE seller_id = #{sellerId} FOR UPDATE
            """)
    SettingRow lockSetting(@Param("sellerId") long sellerId);

    /** 首次保存时建设置行（不能先对不存在的行加锁再插入：间隙锁）。 */
    @Insert("""
            INSERT IGNORE INTO sourcing_setting (seller_id, max_packages, allow_safety_stock_fallback,
            default_low_stock_threshold, version, updated_at) VALUES (#{sellerId}, 3, 0, 10, 0, #{now})
            """)
    int insertSettingIfAbsent(@Param("sellerId") long sellerId, @Param("now") LocalDateTime now);

    @Update("""
            UPDATE sourcing_setting SET max_packages = #{maxPackages}, allow_safety_stock_fallback = #{fallback},
            version = version + 1, updated_at = #{now} WHERE seller_id = #{sellerId} AND version = #{version}
            """)
    int updateSetting(
            @Param("sellerId") long sellerId,
            @Param("maxPackages") int maxPackages,
            @Param("fallback") boolean fallback,
            @Param("version") int expectedVersion,
            @Param("now") LocalDateTime now);

    // ------------------------------------------------------------ 选仓日志

    @Insert("""
            INSERT INTO sourcing_log (id, biz_no, seller_id, ship_to_zip, ship_to_state, candidates, excluded, rule_trace,
            result, split, fallback_used, created_at) VALUES (#{id}, #{bizNo}, #{sellerId}, #{zip}, #{state},
            #{candidates}, #{excluded}, #{trace}, #{result}, #{split}, #{fallback}, #{now})
            """)
    int insertLog(
            @Param("id") long id,
            @Param("bizNo") String bizNo,
            @Param("sellerId") long sellerId,
            @Param("zip") String zip,
            @Param("state") String state,
            @Param("candidates") String candidates,
            @Param("excluded") String excluded,
            @Param("trace") String trace,
            @Param("result") String result,
            @Param("split") boolean split,
            @Param("fallback") boolean fallbackUsed,
            @Param("now") LocalDateTime now);

    @Select({
        "<script>SELECT id, biz_no, seller_id, ship_to_zip, ship_to_state, candidates, excluded, rule_trace, result, split,",
        "fallback_used, created_at FROM sourcing_log WHERE seller_id = #{sellerId}",
        "<if test='bizNo != null'> AND biz_no = #{bizNo}</if>",
        "<if test='from != null'> AND created_at &gt;= #{from}</if>",
        "<if test='to != null'> AND created_at &lt; #{to}</if>",
        "ORDER BY created_at DESC, id DESC LIMIT #{limit} OFFSET #{offset}</script>"
    })
    List<LogRow> logs(
            @Param("sellerId") long sellerId,
            @Param("bizNo") String bizNo,
            @Param("from") LocalDateTime from,
            @Param("to") LocalDateTime to,
            @Param("limit") int limit,
            @Param("offset") long offset);

    @Select({
        "<script>SELECT COUNT(*) FROM sourcing_log WHERE seller_id = #{sellerId}",
        "<if test='bizNo != null'> AND biz_no = #{bizNo}</if>",
        "<if test='from != null'> AND created_at &gt;= #{from}</if>",
        "<if test='to != null'> AND created_at &lt; #{to}</if></script>"
    })
    long countLogs(
            @Param("sellerId") long sellerId,
            @Param("bizNo") String bizNo,
            @Param("from") LocalDateTime from,
            @Param("to") LocalDateTime to);

    class AreaRow {
        public Long warehouseId;
        public String areaType;
        public String areaCode;
        public Boolean excluded;
    }

    class CapabilityRow {
        public Long warehouseId;
        public String serviceType;
        public Long providerId;
        public String zipPrefixes;
        public Boolean enabled;
    }

    class VelocityRow {
        public Long offerId;
        public Long warehouseId;
        public BigDecimal avgDaily30d;
    }

    class ProvinceTransitRow {
        public Long warehouseId;
        public Integer transitDays;
    }

    class ProvinceTransitItemRow {
        public String provinceCode;
        public Integer transitDays;
    }

    class RuleRow {
        public String ruleCode;
        public Integer sortOrder;
        public Boolean enabled;
        public String params;
    }

    class SettingRow {
        public Long sellerId;
        public Integer maxPackages;
        public Boolean allowSafetyStockFallback;
        public BigDecimal defaultLowStockThreshold;
        public Integer version;
    }

    class LogRow {
        public Long id;
        public String bizNo;
        public Long sellerId;
        public String shipToZip;
        public String shipToState;
        public String candidates;
        public String excluded;
        public String ruleTrace;
        public String result;
        public Boolean split;
        public Boolean fallbackUsed;
        public LocalDateTime createdAt;
    }
}
