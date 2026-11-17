package com.yuanyuan.cs.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** cs_case 行。 */
@TableName("cs_case")
public class CaseRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String caseNo;
    public String requestId;

    @TableField("`type`")
    public String type;

    public String subType;
    public String channel;
    public String sourceType;
    public String sourceNo;
    public String requesterType;
    public Long requesterId;
    public String parentOrderNo;
    public String orderNo;
    public String aftersaleNo;
    public Long offerId;
    public Long sellerId;
    /** 业务身份编码（平台 SPI 计划 A6）：取关联订单的身份，与订单无关的工单为空串。 */
    public String bizCode;

    public String priority;
    public String queueCode;
    public String status;
    public Long assigneeId;
    public String subject;
    public LocalDateTime slaFirstResponseAt;
    public LocalDateTime slaResolveAt;
    public LocalDateTime slaPausedAt;
    public LocalDateTime firstRespondedAt;
    public LocalDateTime resolvedAt;
    public String resolutionCode;
    public String resolutionSummary;
    public Integer satisfaction;
    public String satisfactionComment;
    public LocalDateTime satisfactionAt;
    public Integer reopenCount;
    public Integer escalationLevel;
    public LocalDateTime slaEscalatedAt;
    public Integer legalHold;
    public String legalHoldReason;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
