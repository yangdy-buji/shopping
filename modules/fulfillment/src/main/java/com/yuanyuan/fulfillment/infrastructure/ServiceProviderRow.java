package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/** service_provider 行（迭代 6 切片 6A；public 字段，列名下划线自动映射）。 */
@TableName("service_provider")
public class ServiceProviderRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String providerCode;
    public String providerType;
    public Long sellerId;
    public String name;
    public byte[] contactCipher;
    public String integrationMode;
    public String callbackUrl;
    public BigDecimal rating;
    public Integer priority;
    public String status;
    public String suspendReason;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
