package com.yuanyuan.channel.logistics.infrastructure;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 出站调用日志（create_shipment 先登记 Shipment 再购买，重试时据此查已购面单）。 */
@Mapper
public interface OutboundCallMapper {
    @Insert("""
            INSERT INTO logistics_outbound_call (id, provider, operation, idempotency_key, reference, provider_shipment_id,
            status, result, error_code, created_at, updated_at) VALUES (#{id}, #{provider}, #{operation}, #{key},
            #{reference}, #{shipmentId}, #{status}, #{result}, #{error}, #{now}, #{now})
            ON DUPLICATE KEY UPDATE provider_shipment_id = IF(status = 'SUCCEEDED', provider_shipment_id,
            VALUES(provider_shipment_id)), error_code = IF(status = 'SUCCEEDED', error_code, NULL),
            status = IF(status = 'SUCCEEDED', status, VALUES(status)), updated_at = VALUES(updated_at)
            """)
    int upsert(
            @Param("id") long id,
            @Param("provider") String provider,
            @Param("operation") String operation,
            @Param("key") String key,
            @Param("reference") String reference,
            @Param("shipmentId") String shipmentId,
            @Param("status") String status,
            @Param("result") String result,
            @Param("error") String error,
            @Param("now") LocalDateTime now);

    @Select("""
            SELECT id, provider, operation, idempotency_key, reference, provider_shipment_id, status, result, error_code
            FROM logistics_outbound_call WHERE provider = #{provider} AND operation = #{operation}
            AND idempotency_key = #{key}
            """)
    OutboundCallRow find(
            @Param("provider") String provider, @Param("operation") String operation, @Param("key") String key);

    /** 同一幂等键在各提供方的登记（切换提供方后判断该继续用哪家）；按提供方逐个等值查，走 uk_idem。 */
    default List<OutboundCallRow> findAll(String operation, String key, Collection<String> providers) {
        return providers.stream()
                .map(p -> find(p, operation, key))
                .filter(Objects::nonNull)
                .toList();
    }

    @Update("""
            UPDATE logistics_outbound_call SET status = #{status}, result = #{result}, error_code = #{error},
            provider_shipment_id = #{shipmentId}, updated_at = #{now} WHERE provider = #{provider}
            AND operation = #{operation} AND idempotency_key = #{key}
            """)
    int finish(
            @Param("provider") String provider,
            @Param("operation") String operation,
            @Param("key") String key,
            @Param("shipmentId") String shipmentId,
            @Param("status") String status,
            @Param("result") String result,
            @Param("error") String error,
            @Param("now") LocalDateTime now);
}
