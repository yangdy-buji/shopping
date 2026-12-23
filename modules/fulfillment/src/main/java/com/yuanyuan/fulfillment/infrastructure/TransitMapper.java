package com.yuanyuan.fulfillment.infrastructure;

import java.time.LocalDate;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 时效表与承运商非工作日（estimateDelivery）。 */
@Mapper
public interface TransitMapper {

    @Select("""
            SELECT service_level, zone, min_days, max_days FROM transit_time WHERE service_level = #{level}
            AND zone = #{zone}
            """)
    TransitRow transit(@Param("level") String serviceLevel, @Param("zone") int zone);

    @Select("""
            SELECT holiday_date FROM carrier_holiday WHERE carrier_code = #{carrier} AND holiday_date >= #{from}
            AND holiday_date <= #{to}
            """)
    List<LocalDate> holidays(
            @Param("carrier") String carrierCode, @Param("from") LocalDate from, @Param("to") LocalDate to);

    class TransitRow {
        public String serviceLevel;
        public Integer zone;
        public Integer minDays;
        public Integer maxDays;
    }
}
