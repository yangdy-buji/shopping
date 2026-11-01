package com.yuanyuan.channel.logistics.infrastructure;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 物流 webhook 收件箱：(provider, provider_event_id) 唯一，重复投递影响 0 行。 */
@Mapper
public interface LogisticsInboxMapper {
    @Insert("INSERT IGNORE INTO logistics_webhook_inbox (id, provider, provider_event_id, event_type, payload_enc, status,"
            + " received_at) VALUES (#{id}, #{provider}, #{eventId}, #{type}, #{payload}, #{status}, #{now})")
    int insertIgnore(
            @Param("id") long id,
            @Param("provider") String provider,
            @Param("eventId") String eventId,
            @Param("type") String type,
            @Param("payload") String payloadEnc,
            @Param("status") String status,
            @Param("now") LocalDateTime now);
}
