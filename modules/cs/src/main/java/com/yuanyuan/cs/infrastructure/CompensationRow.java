package com.yuanyuan.cs.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/** compensation_order 行。 */
@TableName("compensation_order")
public class CompensationRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String compensationNo;
    public String sourceType;
    public String sourceNo;
    public String caseNo;
    public String aftersaleNo;
    public String orderNo;
    public Long userId;
    public Long sellerId;
    public String bearer;

    @TableField("`type`")
    public String type;

    public BigDecimal baseAmount;

    @TableField("`multiple`")
    public BigDecimal multiple;

    public BigDecimal amount;
    public String currency;
    public String payoutMethod;
    public Long couponId;
    public String payoutRef;
    public Integer approvalLevel;
    public String status;
    public Integer switchedFromCoupon;
    public String reason;
    public String approvalComment;
    public Long createdBy;
    public Long approvedBy;
    public Long secondApprovedBy;
    public LocalDateTime paidAt;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
