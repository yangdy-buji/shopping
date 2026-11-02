package com.yuanyuan.trade.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 收货地址变更记录（order_address_change）；新旧地址为 AES-GCM 密文。 */
@TableName("order_address_change")
public class AddressChangeRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String changeNo;
    public String parentOrderNo;
    public String requestId;
    public Integer fromVersion;
    public Integer toVersion;
    public byte[] oldReceiverEnc;
    public byte[] newReceiverEnc;
    public String oldState;
    public String newState;
    public String feeDiffs;
    public BigDecimal refundAmount;
    public String refundNo;
    public String refundStatus;
    public String riskVerdict;
    public String riskReasons;
    public String operatorType;
    public Long operatorId;
    public String channel;
    public String reason;
    public String currency;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
