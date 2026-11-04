package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** provider_license 行（迭代 6 切片 6A；public 字段，列名下划线自动映射）。 */
@TableName("provider_license")
public class ProviderLicenseRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public Long providerId;
    public Long technicianId;
    public String licenseType;
    public String licenseNo;
    public String issuingState;
    public String scope;
    public String fileKey;
    public LocalDate validFrom;
    public LocalDate validTo;
    public String status;
    public Long reviewedBy;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
