package com.yuanyuan.cs.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/** compensation_approval_rule 行。 */
@TableName("compensation_approval_rule")
public class ApprovalRuleRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    @TableField("`type`")
    public String type;

    public String bearer;
    public BigDecimal maxAmount;
    public Integer approvalLevel;
    public String approverRole;
    public String status;
    public Long updatedBy;
    public LocalDateTime updatedAt;
}
