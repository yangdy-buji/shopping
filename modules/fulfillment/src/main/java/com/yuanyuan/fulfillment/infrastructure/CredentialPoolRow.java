package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** credential_pool 行（凭证库存池；迭代 5 切片 5A）。 */
@TableName("credential_pool")
public class CredentialPoolRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public Long sellerId;
    public Long offerId;
    public String batchNo;
    public byte[] secretCipher;
    public String secretFingerprint;
    public String status;
    public String allocatedOrderNo;
    public Long allocatedItemId;
    public LocalDateTime allocatedAt;
    public LocalDateTime voidedAt;
    public LocalDateTime createdAt;
}
