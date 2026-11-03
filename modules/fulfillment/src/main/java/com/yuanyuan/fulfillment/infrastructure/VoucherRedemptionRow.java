package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** voucher_redemption 行（服务券核销流水；迭代 5 切片 5A）。 */
@TableName("voucher_redemption")
public class VoucherRedemptionRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String redemptionNo;
    public String voucherNo;
    public String orderNo;
    public Long sellerId;
    public Integer uses;
    public Long storeId;
    public Long operatorId;
    public String deviceId;
    public String requestId;
    public LocalDateTime redeemedAt;
    public LocalDateTime reversedAt;
    public Long reversedBy;
}
