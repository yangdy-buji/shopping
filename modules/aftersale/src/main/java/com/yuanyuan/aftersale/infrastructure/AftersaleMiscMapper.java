package com.yuanyuan.aftersale.infrastructure;

import com.yuanyuan.aftersale.infrastructure.AftersaleRows.EvidenceRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.LogRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ReasonRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ReturnShipmentRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.TimeoutConfigRow;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 时间线、凭证、退货物流、原因与超时配置、幂等登记、免审资格。 */
@Mapper
public interface AftersaleMiscMapper {

    @Insert(
            "INSERT INTO aftersale_log (id, aftersale_no, actor_type, actor_id, action, from_status, to_status, content,"
                    + " proposed_amount, visible_to_buyer, created_at) VALUES (#{r.id}, #{r.aftersaleNo}, #{r.actorType}, #{r.actorId},"
                    + " #{r.action}, #{r.fromStatus}, #{r.toStatus}, #{r.content}, #{r.proposedAmount}, #{r.visibleToBuyer},"
                    + " #{r.createdAt})")
    int insertLog(@Param("r") LogRow row);

    /** 把状态迁移并入已写的日志行（如验收：先写带凭证的验收日志，随后的迁移不再另写一行）。 */
    @Update("UPDATE aftersale_log SET from_status = #{from}, to_status = #{to} WHERE id = #{id}")
    int setLogTransition(@Param("id") long logId, @Param("from") String fromStatus, @Param("to") String toStatus);

    @Select("SELECT * FROM aftersale_log WHERE aftersale_no = #{no} ORDER BY created_at, id")
    List<LogRow> logs(@Param("no") String aftersaleNo);

    @Insert(
            "INSERT INTO aftersale_evidence (id, aftersale_no, log_id, uploader_type, file_key, mime_type, created_at)"
                    + " VALUES (#{r.id}, #{r.aftersaleNo}, #{r.logId}, #{r.uploaderType}, #{r.fileKey}, #{r.mimeType}, #{r.createdAt})")
    int insertEvidence(@Param("r") EvidenceRow row);

    @Select("SELECT * FROM aftersale_evidence WHERE aftersale_no = #{no} ORDER BY id")
    List<EvidenceRow> evidence(@Param("no") String aftersaleNo);

    @Insert(
            "INSERT INTO return_shipment (id, aftersale_no, method, package_no, carrier_code, tracking_no, label_id, label_url,"
                    + " qr_code_url, label_fee, charge_buyer, label_expires_at, currency, ship_by, shipped_at, signed_at, signed_zip,"
                    + " in_transit_deadline_at, label_voided, created_at, updated_at, version) VALUES (#{r.id}, #{r.aftersaleNo},"
                    + " #{r.method}, #{r.packageNo}, #{r.carrierCode}, #{r.trackingNo}, #{r.labelId}, #{r.labelUrl}, #{r.qrCodeUrl},"
                    + " #{r.labelFee}, #{r.chargeBuyer}, #{r.labelExpiresAt}, #{r.currency}, #{r.shipBy}, #{r.shippedAt}, #{r.signedAt}, #{r.signedZip},"
                    + " #{r.inTransitDeadlineAt}, 0, #{r.createdAt}, #{r.updatedAt}, 0)")
    int insertShipment(@Param("r") ReturnShipmentRow row);

    @Select("SELECT * FROM return_shipment WHERE aftersale_no = #{no}")
    ReturnShipmentRow shipment(@Param("no") String aftersaleNo);

    /** 列表页一次取一页售后单的退货运单（每个售后单至多一条）。 */
    @Select("<script>SELECT * FROM return_shipment WHERE aftersale_no IN"
            + "<foreach collection='nos' item='n' open='(' separator=',' close=')'>#{n}</foreach></script>")
    List<ReturnShipmentRow> shipmentsOf(@Param("nos") Collection<String> aftersaleNos);

    @Select("SELECT * FROM return_shipment WHERE carrier_code = #{carrier} AND tracking_no = #{trackingNo} LIMIT 1")
    ReturnShipmentRow shipmentByTracking(@Param("carrier") String carrierCode, @Param("trackingNo") String trackingNo);

    @Update(
            "UPDATE return_shipment SET method = #{r.method}, package_no = #{r.packageNo}, carrier_code = #{r.carrierCode},"
                    + " tracking_no = #{r.trackingNo}, label_id = #{r.labelId}, label_url = #{r.labelUrl}, qr_code_url = #{r.qrCodeUrl},"
                    + " label_fee = #{r.labelFee}, charge_buyer = #{r.chargeBuyer}, label_expires_at = #{r.labelExpiresAt}, ship_by = #{r.shipBy},"
                    + " shipped_at = #{r.shippedAt}, signed_at = #{r.signedAt}, signed_zip = #{r.signedZip},"
                    + " in_transit_deadline_at = #{r.inTransitDeadlineAt}, inspect_result = #{r.inspectResult},"
                    + " inspect_remark = #{r.inspectRemark}, inspector_id = #{r.inspectorId}, inspected_at = #{r.inspectedAt},"
                    + " label_voided = #{r.labelVoided}, updated_at = #{r.updatedAt}, version = version + 1"
                    + " WHERE id = #{r.id} AND version = #{r.version}")
    int updateShipment(@Param("r") ReturnShipmentRow row);

    /**
     * 抢占面单购买占位（变更 iteration-4 #240）：每个售后单一行（uk_aftersale），还没有面单、未作废且没有未过期的占位时才写入令牌与租约。
     * 返回 1 = 抢到，可以调履约买面单；0 = 已有面单 / 另一请求正在购买。
     */
    @Update("UPDATE return_shipment SET label_claim_token = #{token}, label_claim_until = #{until}"
            + " WHERE id = #{id} AND label_url IS NULL AND label_voided = 0"
            + " AND (label_claim_until IS NULL OR label_claim_until <= #{now})")
    int claimLabel(
            @Param("id") long id,
            @Param("token") String token,
            @Param("until") LocalDateTime until,
            @Param("now") LocalDateTime now);

    /** 释放自己的占位（回写完成或购买失败）；占位已被接管时不动。 */
    @Update("UPDATE return_shipment SET label_claim_token = NULL, label_claim_until = NULL"
            + " WHERE id = #{id} AND label_claim_token = #{token}")
    int releaseLabelClaim(@Param("id") long id, @Param("token") String token);

    // ---------------------------------------------------------------- 退货跟进（变更 iteration-5 #711–#713）

    /** 记一次面单购买失败（E28）：次数 + 1、原因、下次重试时间；已有面单或已最终失败时不动。 */
    @Update("UPDATE return_shipment SET label_fail_count = label_fail_count + 1, label_fail_reason = #{reason},"
            + " label_retry_at = #{retryAt}, updated_at = #{now}"
            + " WHERE id = #{id} AND label_url IS NULL AND label_failed_at IS NULL")
    int recordLabelFailure(
            @Param("id") long id,
            @Param("reason") String reason,
            @Param("retryAt") LocalDateTime retryAt,
            @Param("now") LocalDateTime now);

    /** 标记最终失败（E28）：返回 1 = 本次标记（只建一次客服工单），0 = 已标记过。 */
    @Update("UPDATE return_shipment SET label_failed_at = #{now}, label_retry_at = NULL, updated_at = #{now}"
            + " WHERE id = #{id} AND label_failed_at IS NULL")
    int markLabelFailed(@Param("id") long id, @Param("now") LocalDateTime now);

    /** 面单买到后清空失败记录（保留 label_failed_at 不会出现：最终失败后不再自动购买）。 */
    @Update("UPDATE return_shipment SET label_fail_count = 0, label_fail_reason = NULL, label_retry_at = NULL"
            + " WHERE id = #{id} AND (label_fail_count > 0 OR label_retry_at IS NOT NULL)")
    int clearLabelFailure(@Param("id") long id);

    /** 不再需要重试（已改自寄、已关闭或另一请求正在购买）：清掉重试时间，避免每轮重复扫描。 */
    @Update("UPDATE return_shipment SET label_retry_at = NULL WHERE id = #{id} AND label_url IS NULL")
    int clearLabelRetry(@Param("id") long id);

    /** 到期待重试的面单（aftersale.compensate，idx_label_retry）。 */
    @Select("SELECT aftersale_no FROM return_shipment WHERE label_retry_at <= #{now} AND label_url IS NULL"
            + " AND label_voided = 0 AND label_failed_at IS NULL AND method <> 'BUYER_SELF'"
            + " ORDER BY label_retry_at LIMIT #{limit}")
    List<String> dueLabelRetries(@Param("now") LocalDateTime now, @Param("limit") int limit);

    /**
     * 退货在途超时候选（E29，idx_in_transit 游标翻页）：截止已过、未签收、未验收（仓库按实物先验收的不算未到仓）、未转过客服；
     * 不限售后单状态但排除已关闭（同模块 aftersale_order，避免永不转的行占满每轮名额），逐单锁内复核。
     */
    @Select("SELECT r.* FROM return_shipment r JOIN aftersale_order o ON o.aftersale_no = r.aftersale_no"
            + " WHERE r.in_transit_deadline_at <= #{now} AND r.signed_at IS NULL AND r.inspected_at IS NULL"
            + " AND r.overdue_case_at IS NULL AND o.status <> 'CLOSED' AND (r.in_transit_deadline_at > #{afterDeadline}"
            + " OR (r.in_transit_deadline_at = #{afterDeadline} AND r.id > #{afterId}))"
            + " ORDER BY r.in_transit_deadline_at, r.id LIMIT #{limit}")
    List<ReturnShipmentRow> overdueInTransit(
            @Param("now") LocalDateTime now,
            @Param("afterDeadline") LocalDateTime afterDeadline,
            @Param("afterId") long afterId,
            @Param("limit") int limit);

    /** 标记已转客服（在途超时，E29；节点超时 TRANSFER_TO_CS 共用）：返回 1 = 本次标记。 */
    @Update("UPDATE return_shipment SET overdue_case_at = #{now}, updated_at = #{now}"
            + " WHERE id = #{id} AND overdue_case_at IS NULL")
    int markOverdueCase(@Param("id") long id, @Param("now") LocalDateTime now);

    /** 记退货包裹轨迹异常（E30）；乱序到达的旧事件不覆盖新的。 */
    @Update("UPDATE return_shipment SET track_exception = #{status}, track_exception_at = #{at}, updated_at = #{now}"
            + " WHERE id = #{id} AND (track_exception_at IS NULL OR track_exception_at <= #{at})")
    int recordTrackException(
            @Param("id") long id,
            @Param("status") String status,
            @Param("at") LocalDateTime at,
            @Param("now") LocalDateTime now);

    /** 标记轨迹异常已转客服（E30）：返回 1 = 本次标记。 */
    @Update("UPDATE return_shipment SET exception_case_at = #{now}, updated_at = #{now}"
            + " WHERE id = #{id} AND exception_case_at IS NULL")
    int markExceptionCase(@Param("id") long id, @Param("now") LocalDateTime now);

    @Select("SELECT * FROM aftersale_reason ORDER BY sort_no, code")
    List<ReasonRow> reasons();

    @Select("SELECT * FROM aftersale_timeout_config ORDER BY node, sub_node, aftersale_type")
    List<TimeoutConfigRow> timeoutConfigs();

    @Insert(
            "INSERT INTO aftersale_timeout_config (aftersale_type, node, sub_node, timeout_minutes, timeout_action, updated_by,"
                    + " updated_at) VALUES (#{r.aftersaleType}, #{r.node}, #{r.subNode}, #{r.timeoutMinutes}, #{r.timeoutAction},"
                    + " #{r.updatedBy}, #{r.updatedAt}) ON DUPLICATE KEY UPDATE timeout_minutes = VALUES(timeout_minutes),"
                    + " timeout_action = VALUES(timeout_action), updated_by = VALUES(updated_by), updated_at = VALUES(updated_at)")
    int upsertTimeoutConfig(@Param("r") TimeoutConfigRow row);

    /** 幂等登记：首次影响 1 行。 */
    @Insert(
            "INSERT IGNORE INTO aftersale_request (request_key, aftersale_no, created_at) VALUES (#{key}, #{no}, #{now})")
    int registerRequest(@Param("key") String key, @Param("no") String aftersaleNo, @Param("now") LocalDateTime now);

    @Select("SELECT aftersale_no FROM aftersale_request WHERE request_key = #{key}")
    String requestOwner(@Param("key") String key);

    @Update("UPDATE aftersale_request SET aftersale_no = #{no} WHERE request_key = #{key}")
    int bindRequest(@Param("key") String key, @Param("no") String aftersaleNo);

    /**
     * 按业务键串行的锚点：一条语句建行或对已有行加排他锁（须在事务内，锁随事务释放）。
     * 不用“INSERT IGNORE + SELECT … FOR UPDATE”：撞键时 INSERT 先拿共享锁，两个事务都持 S 锁再申请 X 锁会死锁。
     */
    @Insert("INSERT INTO aftersale_request (request_key, aftersale_no, created_at) VALUES (#{key}, NULL, #{now})"
            + " ON DUPLICATE KEY UPDATE request_key = request_key")
    int lockAnchor(@Param("key") String key, @Param("now") LocalDateTime now);

    @Insert("INSERT INTO aftersale_fast_track (order_no, reason, source_event_id, created_at, revoked_at) VALUES"
            + " (#{orderNo}, #{reason}, #{eventId}, #{now}, NULL) ON DUPLICATE KEY UPDATE source_event_id = VALUES(source_event_id),"
            + " created_at = VALUES(created_at), revoked_at = NULL")
    int grantFastTrack(
            @Param("orderNo") String orderNo,
            @Param("reason") String reason,
            @Param("eventId") String eventId,
            @Param("now") LocalDateTime now);

    @Update("UPDATE aftersale_fast_track SET revoked_at = #{now} WHERE order_no = #{orderNo} AND reason = #{reason}"
            + " AND revoked_at IS NULL")
    int revokeFastTrack(
            @Param("orderNo") String orderNo, @Param("reason") String reason, @Param("now") LocalDateTime now);

    @Select("SELECT reason FROM aftersale_fast_track WHERE order_no = #{orderNo} AND revoked_at IS NULL")
    List<String> activeFastTracks(@Param("orderNo") String orderNo);
}
