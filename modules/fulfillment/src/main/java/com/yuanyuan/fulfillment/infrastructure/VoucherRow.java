package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/** voucher 行（服务券；迭代 5 切片 5A）。 */
@TableName("voucher")
public class VoucherRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String voucherNo;
    public String fulfillmentNo;
    public String orderNo;
    public Long itemId;
    public Integer unitSeq;
    public Long buyerId;
    public Long sellerId;
    public Long offerId;
    public Long productId;
    public String title;
    public Integer totalUses;
    public Integer usedUses;
    public Integer frozenUses;
    public Integer refundedUses;
    public Integer expiredUses;
    public BigDecimal payAmount;
    public BigDecimal refundedAmount;
    public String currency;
    public String status;
    public String refundPolicy;
    public Integer maxUsesPerRedemption;
    public LocalDateTime validFrom;
    public LocalDateTime validTo;
    public String storeScope;
    public String backupCodeHash;
    public byte[] backupCodeCipher;
    public String phoneLast4Hash;
    public LocalDateTime expiryRemindedAt;
    public LocalDateTime expiredAt;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
