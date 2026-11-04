package com.yuanyuan.notification.infrastructure;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface PreferenceMapper {

    @Select("""
            SELECT recipient_type, recipient_id, category, channel, opted_in, consent_source, consent_text_version, updated_at
              FROM notification_preference
             WHERE recipient_type = #{type} AND recipient_id = #{id}""")
    List<PreferenceRow> findByRecipient(@Param("type") String recipientType, @Param("id") long recipientId);

    @Select("""
            SELECT recipient_type, recipient_id, category, channel, opted_in, consent_source, consent_text_version, updated_at
              FROM notification_preference
             WHERE recipient_type = #{type} AND recipient_id = #{id} AND category = #{category} AND channel = #{channel}""")
    PreferenceRow find(
            @Param("type") String recipientType,
            @Param("id") long recipientId,
            @Param("category") String category,
            @Param("channel") String channel);

    /** 按时间写入：事件可能乱序到达（同一买家先后改两次），较旧的一次不覆盖较新的状态。赋值从左到右求值：updated_at 必须最后。 */
    @Insert("""
            INSERT INTO notification_preference
              (recipient_type, recipient_id, category, channel, opted_in, consent_source, consent_text_version, updated_at)
            VALUES (#{type}, #{id}, #{category}, #{channel}, #{optedIn}, #{source}, #{version}, #{at})
            ON DUPLICATE KEY UPDATE
              opted_in = IF(VALUES(updated_at) >= updated_at, VALUES(opted_in), opted_in),
              consent_source = IF(VALUES(updated_at) >= updated_at, VALUES(consent_source), consent_source),
              consent_text_version = IF(VALUES(updated_at) >= updated_at, VALUES(consent_text_version), consent_text_version),
              updated_at = GREATEST(VALUES(updated_at), updated_at)""")
    int upsert(
            @Param("type") String recipientType,
            @Param("id") long recipientId,
            @Param("category") String category,
            @Param("channel") String channel,
            @Param("optedIn") boolean optedIn,
            @Param("source") String source,
            @Param("version") String textVersion,
            @Param("at") LocalDateTime at);

    @Delete("DELETE FROM notification_preference WHERE recipient_type = #{type} AND recipient_id = #{id}")
    int deleteAll(@Param("type") String recipientType, @Param("id") long recipientId);
}
