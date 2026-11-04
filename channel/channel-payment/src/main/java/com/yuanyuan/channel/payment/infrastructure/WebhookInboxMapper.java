package com.yuanyuan.channel.payment.infrastructure;

import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 支付 webhook 收件箱：(provider, channel_event_id) 唯一，重复投递 INSERT IGNORE 影响 0 行。 */
@Mapper
public interface WebhookInboxMapper {

    @Insert(
            "INSERT IGNORE INTO payment_webhook_inbox (id, provider, channel_event_id, raw_type, standard_type, payload_enc,"
                    + " status, received_at) VALUES (#{id}, #{provider}, #{eventId}, #{rawType}, #{standardType}, #{payload},"
                    + " #{status}, #{now})")
    int insertIgnore(
            @Param("id") long id,
            @Param("provider") String provider,
            @Param("eventId") String eventId,
            @Param("rawType") String rawType,
            @Param("standardType") String standardType,
            @Param("payload") String payloadEnc,
            @Param("status") String status,
            @Param("now") LocalDateTime now);

    /** 到期清理（变更 iteration-5 #330）。 */
    @org.apache.ibatis.annotations.Delete(
            "DELETE FROM payment_webhook_inbox WHERE received_at < #{cutoff} LIMIT #{limit}")
    int deleteOlderThan(
            @org.apache.ibatis.annotations.Param("cutoff") java.time.LocalDateTime cutoff,
            @org.apache.ibatis.annotations.Param("limit") int limit);
}
