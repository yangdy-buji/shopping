package com.yuanyuan.invoice.infrastructure;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 开票记录（cn-#39）。更新一律带 version 条件。 */
@Mapper
public interface InvoiceRecordMapper {

    @Insert(
            "INSERT INTO invoice_record (record_no, request_id, order_no, type, original_record_no, red_reason, special, title_rev,"
                    + " status, amount, tax_amount, currency, lines_json, attempts, polls, next_retry_at, red_of, created_at, updated_at, version)"
                    + " VALUES (#{r.recordNo}, #{r.requestId}, #{r.orderNo}, #{r.type}, #{r.originalRecordNo}, #{r.redReason}, #{r.special},"
                    + " #{r.titleRev}, #{r.status}, #{r.amount}, #{r.taxAmount}, #{r.currency}, #{r.linesJson}, 0, 0, #{r.nextRetryAt},"
                    + " #{r.redOf}, #{r.createdAt}, #{r.updatedAt}, 0)")
    int insert(@Param("r") InvoiceRecordRow r);

    @Select("SELECT * FROM invoice_record WHERE record_no = #{recordNo}")
    InvoiceRecordRow find(@Param("recordNo") String recordNo);

    @Select("SELECT * FROM invoice_record WHERE request_id = #{requestId} ORDER BY created_at DESC, record_no DESC")
    List<InvoiceRecordRow> byRequest(@Param("requestId") long requestId);

    @Select("SELECT COUNT(*) FROM invoice_record WHERE request_id = #{requestId}")
    int countByRequest(@Param("requestId") long requestId);

    /** 当前有效蓝票（已开具、未被红冲）。 */
    @Select("SELECT * FROM invoice_record WHERE request_id = #{requestId} AND type = 'BLUE' AND status = 'ISSUED'"
            + " ORDER BY created_at DESC LIMIT 1")
    InvoiceRecordRow activeBlue(@Param("requestId") long requestId);

    @Select("SELECT * FROM invoice_record WHERE status IN ('SUBMITTING', 'PROCESSING') AND next_retry_at <= #{now}"
            + " ORDER BY next_retry_at LIMIT #{limit}")
    List<InvoiceRecordRow> due(@Param("now") LocalDateTime now, @Param("limit") int limit);

    /** 调用服务商前占住（租约）：影响 0 行说明别的节点已占住或状态已变。 */
    @Update("UPDATE invoice_record SET next_retry_at = #{leaseUntil}, updated_at = #{now}, version = version + 1"
            + " WHERE record_no = #{recordNo} AND status = #{status} AND version = #{version}")
    int claim(
            @Param("recordNo") String recordNo,
            @Param("status") String status,
            @Param("version") int version,
            @Param("leaseUntil") LocalDateTime leaseUntil,
            @Param("now") LocalDateTime now);

    @Update(
            "UPDATE invoice_record SET status = #{r.status}, provider_serial_no = #{r.providerSerialNo}, invoice_no = #{r.invoiceNo},"
                    + " issued_at = #{r.issuedAt}, pdf_url = #{r.pdfUrl}, ofd_url = #{r.ofdUrl}, reason_code = #{r.reasonCode},"
                    + " detail = #{r.detail}, attempts = #{r.attempts}, polls = #{r.polls}, next_retry_at = #{r.nextRetryAt},"
                    + " operator_id = #{r.operatorId}, red_of = #{r.redOf}, updated_at = #{r.updatedAt}, version = version + 1"
                    + " WHERE record_no = #{r.recordNo} AND version = #{r.version}")
    int update(@Param("r") InvoiceRecordRow r);
}
