package com.yuanyuan.cs.infrastructure;

import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface QueueMapper {

    @Select("SELECT COUNT(*) FROM cs_queue WHERE queue_code = #{code} AND status = 'ACTIVE'")
    int countActive(@Param("code") String queueCode);

    @Select("SELECT business_hours FROM cs_queue WHERE queue_code = #{code}")
    String businessHours(@Param("code") String queueCode);

    @Select("SELECT assign_mode FROM cs_queue WHERE queue_code = #{code} AND status = 'ACTIVE'")
    String assignMode(@Param("code") String queueCode);

    @Select(
            "SELECT queue_code, name, case_types, assign_mode, business_hours, status FROM cs_queue ORDER BY queue_code")
    java.util.List<QueueRow> list();

    @Insert("INSERT INTO cs_queue (queue_code, name, case_types, assign_mode, business_hours, status, updated_at)"
            + " VALUES (#{code}, #{name}, #{types}, #{mode}, #{hours}, #{status}, #{now})"
            + " ON DUPLICATE KEY UPDATE name = VALUES(name), case_types = VALUES(case_types), assign_mode = VALUES(assign_mode),"
            + " business_hours = VALUES(business_hours), status = VALUES(status), updated_at = VALUES(updated_at)")
    int upsert(
            @Param("code") String code,
            @Param("name") String name,
            @Param("types") String caseTypesJson,
            @Param("mode") String assignMode,
            @Param("hours") String businessHoursJson,
            @Param("status") String status,
            @Param("now") LocalDateTime now);
}
