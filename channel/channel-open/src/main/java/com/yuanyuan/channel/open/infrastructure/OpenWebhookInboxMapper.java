package com.yuanyuan.channel.open.infrastructure;

import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 客服工具 webhook 收件箱：(provider, channel_event_id) 唯一，重复投递 INSERT IGNORE 影响 0 行。 */
@Mapper
public interface OpenWebhookInboxMapper {

    @Insert(
            "INSERT IGNORE INTO open_webhook_inbox (id, provider, channel_event_id, event_type, payload_enc, status, received_at)"
                    + " VALUES (#{id}, #{provider}, #{eventId}, #{eventType}, #{payload}, #{status}, #{now})")
    int insertIgnore(
            @Param("id") long id,
            @Param("provider") String provider,
            @Param("eventId") String channelEventId,
            @Param("eventType") String eventType,
            @Param("payload") String payloadEnc,
            @Param("status") String status,
            @Param("now") LocalDateTime now);

    /** 到期清理（变更 iteration-5 #330）。 */
    @org.apache.ibatis.annotations.Delete("DELETE FROM open_webhook_inbox WHERE received_at < #{cutoff} LIMIT #{limit}")
    int deleteOlderThan(@Param("cutoff") LocalDateTime cutoff, @Param("limit") int limit);
}
