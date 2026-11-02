package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** package 行（public 字段，列名下划线自动映射）。 */
@TableName("`package`")
public class PackageRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String packageNo;
    public String direction;
    public String bizNo;
    public String orderNo;
    public Integer seq;
    public Long sellerId;
    public Long warehouseId;
    public String carrierCode;
    public String serviceLevel;
    public String trackingNo;
    public String provider;
    public String carrierNameOther;
    public String trackingUrl;
    public Integer trackingEditCount;
    public String claimedTrackingNo;
    public String providerShipmentId;
    public String packagingCode;
    public BigDecimal weightOz;
    public BigDecimal lengthIn;
    public BigDecimal widthIn;
    public BigDecimal heightIn;
    public String labelUrl;
    public String labelFormat;
    public String qrCodeUrl;
    public BigDecimal postageCost;
    public BigDecimal costAdjustment;
    public BigDecimal insuredValue;
    public Boolean signatureRequired;
    public Boolean chargeBuyer;
    public String claimStatus;
    public BigDecimal claimAmount;
    public LocalDateTime claimDeadlineAt;
    public String currency;
    public String status;
    public String voidStatus;
    public Integer voidAttempts;
    public String trackStatus;
    public String riskFlag;
    public String destZip;
    public String deliveredZip;
    public Boolean signatureObtained;
    public Boolean deliveryPhoto;
    public LocalDate estDeliveryFrom;
    public LocalDate estDeliveryTo;
    public String latestEvent;
    public String handoverBatchNo;
    public String idempotencyKey;
    public LocalDateTime scannedAt;
    public LocalDateTime labeledAt;
    public LocalDateTime outboundAt;
    public LocalDateTime pickedUpAt;
    public LocalDateTime deliveredAt;
    public LocalDateTime lostAt;
    public LocalDateTime lastTrackAt;
    /** 兜底轮询游标（V202612218301）：只记轮询时间，不代表有新轨迹。 */
    public LocalDateTime lastPolledAt;

    public Boolean staleAlerted;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
