package com.yuanyuan.merchant.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("seller_application")
public class SellerApplicationRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public Long sellerId;
    public String kind;
    public String status;
    public String legalName;
    public String shopName;
    public String businessType;
    public String registrationNo;
    public String categories;
    public byte[] profileEnc;
    public String documents;
    public Long submittedBy;
    public LocalDateTime submittedAt;
    public Long reviewedBy;
    public LocalDateTime reviewedAt;
    public String reviewNote;
}
