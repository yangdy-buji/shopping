package com.yuanyuan.channel.logistics.infrastructure;

import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 物流 webhook 收件箱：(provider, provider_event_id) 唯一，重复投递影响 0 行。 */
@Mapper
public interface LogisticsInboxMapper {
    @Insert("""
            INSERT IGNORE INTO logistics_webhook_inbox (id, provider, provider_event_id, event_type, payload_enc, status,
            received_at) VALUES (#{id}, #{provider}, #{eventId}, #{type}, #{payload}, #{status}, #{now})
            """)
    int insertIgnore(
            @Param("id") long id,
            @Param("provider") String provider,
            @Param("eventId") String eventId,
            @Param("type") String type,
            @Param("payload") String payloadEnc,
            @Param("status") String status,
            @Param("now") LocalDateTime now);

    /** 到期清理（变更 iteration-5 #330）。 */
    @org.apache.ibatis.annotations.Delete(
            "DELETE FROM logistics_webhook_inbox WHERE received_at < #{cutoff} LIMIT #{limit}")
    int deleteOlderThan(@Param("cutoff") LocalDateTime cutoff, @Param("limit") int limit);
}
