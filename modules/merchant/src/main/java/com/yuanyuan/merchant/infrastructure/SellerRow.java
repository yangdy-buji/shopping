package com.yuanyuan.merchant.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.yuanyuan.common.model.CooperationMode;
import java.time.LocalDateTime;

@TableName("seller")
public class SellerRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String name;
    public String type;
    public String status;
    public CooperationMode cooperationMode;
    public String legalName;
    public String contactEmail;
    /** 最近一次审核通过或商家确认资料没变的时间（iteration-5 #1069）。 */
    public LocalDateTime profileConfirmedAt;

    public LocalDateTime profileRemindedAt;
    /** OPERATOR / PROFILE_REVIEW，没暂停为空。 */
    public String suspendReason;

    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
