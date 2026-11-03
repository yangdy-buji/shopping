package com.yuanyuan.aftersale.infrastructure;

import com.yuanyuan.aftersale.infrastructure.AftersaleRows.EvidenceRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.LogRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ReasonRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ReturnShipmentRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.TimeoutConfigRow;
import java.time.LocalDateTime;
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
