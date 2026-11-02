package com.yuanyuan.promotion.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** coupon_issue_batch 行。 */
@TableName("coupon_issue_batch")
public class CouponIssueBatchRow {
    @TableId(type = IdType.INPUT)
    public String batchNo;

    public Long sellerId;
    public Long templateId;
    public String targetType;
    public String buyerIds;
    public String caseNo;
    public Boolean notify;
    public Integer planned;
    public Integer issued;
    public Integer skipped;
    public String status;
    public String failReason;
    public Long operatorId;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
