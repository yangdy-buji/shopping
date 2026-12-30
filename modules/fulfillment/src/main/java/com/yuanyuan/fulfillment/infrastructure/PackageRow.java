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
    /** 包裹所属子单的业务身份（平台 SPI A9，platform-spi #72）：建包裹时写入，之后不变；只存储与传递，不参与判定。 */
    public String bizCode;

    public Integer seq;
    public Long sellerId;
    public Long warehouseId;
    public String carrierCode;
    public String serviceLevel;
    public String trackingNo;
    public String provider;
    /**
     * 没有经平台打单的包裹（手工录运单号、买家自寄）订阅轨迹时用的提供方（cn-#126）：切换当前提供方后，轨迹仍向它查。打单的包裹看 {@link #provider}。
     * 存量为空，按部署缺省的提供方。
     */
    public String trackingProvider;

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
    /** 承运商已出账的实际运费合计（cn-#126）；此时 postageCost + costAdjustment 等于它。 */
    public BigDecimal actualCost;

    public BigDecimal chargedWeightOz;
    public LocalDateTime actualCostAt;
    public Integer costQueryAttempts;
    public LocalDateTime costNextQueryAt;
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
    /** 面单自动打印（cn-#165）：领取时刻、领取次数、第一次打印时刻（自动或人工）。 */
    public LocalDateTime printClaimedAt;

    public Integer printAttempts;
    public LocalDateTime printedAt;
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
