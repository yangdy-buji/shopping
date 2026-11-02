package com.yuanyuan.user.infrastructure;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface ConsentStateMapper {
    @Insert(
            "INSERT INTO consent_state (subject_type, subject_id, purpose, status, text_version, updated_at) "
                    + "VALUES (#{type}, #{id}, #{purpose}, #{status}, #{version}, #{at}) "
                    + "ON DUPLICATE KEY UPDATE status = VALUES(status), text_version = VALUES(text_version), updated_at = VALUES(updated_at)")
    int upsert(
            @Param("type") String subjectType,
            @Param("id") String subjectId,
            @Param("purpose") String purpose,
            @Param("status") String status,
            @Param("version") String textVersion,
            @Param("at") LocalDateTime at);

    @Select("SELECT subject_type, subject_id, purpose, status, text_version, updated_at FROM consent_state "
            + "WHERE subject_type = #{type} AND subject_id = #{id}")
    List<ConsentStateRow> findBySubject(@Param("type") String subjectType, @Param("id") String subjectId);
}
