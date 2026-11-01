package com.yuanyuan.channel.logistics.infrastructure;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 标准承运商 ↔ 供应商承运商编码。 */
@Mapper
public interface CarrierMappingMapper {
    @Select("SELECT carrier_code, provider_carrier_code FROM carrier_mapping WHERE provider = #{provider}")
    List<CarrierMappingRow> list(@Param("provider") String provider);
}
