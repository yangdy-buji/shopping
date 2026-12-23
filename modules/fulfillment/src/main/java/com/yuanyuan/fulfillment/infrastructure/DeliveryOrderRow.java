package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.yuanyuan.common.model.DeliveryBy;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** delivery_order 行（public 字段，列名下划线自动映射）。 */
@TableName("delivery_order")
public class DeliveryOrderRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String deliveryNo;
    public String fulfillmentNo;
    public String orderNo;
    public String parentOrderNo;
    /** 子单业务身份（平台 SPI A5）：正向取履约命令，改派拆单与补发沿用原发货单；只存储与传递。 */
    public String bizCode;

    public Long sellerId;
    public Long buyerId;
    public Long warehouseId;
    public Long shipFromAddressId;
    public String shipMode;
    /** 直发：交接后的采购单号；空 = 未交接（平台 SPI S6）。 */
    public String supplierPoNo;

    public LocalDateTime handoffAt;
    public Integer handoffAttempts;
    /** 直发：待处理的供应链异常，处理后置空。 */
    public String supplierIssue;
    /** 迭代 6 切片 6A：PROVIDER_DELIVERY 时实际提货的服务方与关联工单。 */
    public Long serviceProviderId;

    public String workOrderNo;
    public DeliveryBy deliveryBy;
    public String deliveryType;
    public Integer seq;
    public String sourceBizNo;
    public Boolean splitByReallocation;
    public String aftersaleHold;
    public String status;
    public byte[] receiverSnapshot;
    public String receiverZip;
    public String receiverState;
    public String receiverCity;
    /** 省级名称（中国地址），美国站为空串（中国站设计 §5.5，cn-#24）。 */
    public String receiverProvince;
    /** 区 / 县（中国地址），美国站为空串。 */
    public String receiverDistrict;
    /** 行政区划代码（中国地址），美国站为空。 */
    public String receiverRegionCode;

    public Integer addressVersion;
    public Boolean addressChanged;
    public Boolean riskHold;
    /** 非空 = 被该拒付号暂停打单与发货（迭代 4）。 */
    public String disputeHold;

    public LocalDateTime autoLabelAt;
    public Integer labelAttempts;
    public String labelFailReason;
    /** 供应商给出的失败说明（已去掉个人信息，cn-#93），随 labelFailReason 写入与清空。 */
    public String labelFailDetail;

    public String shipRemark;
    public String workInstructions;
    public LocalDateTime promisedShipBy;
    public LocalDateTime currentShipBy;
    public LocalDateTime promisedDeliveryLatest;
    public String delayNoticeStatus;
    public Integer delaySeq;
    public String delayConsent;
    public LocalDateTime consentDeadlineAt;
    public LocalDate registeredNewShipBy;
    public Boolean shipReminded;
    public Boolean overdueFlag;
    public LocalDateTime firstPickupAt;
    public String pickupCheckStatus;
    public Long shippedBy;
    public LocalDateTime interceptedAt;
    public LocalDateTime shippedAt;
    public LocalDateTime deliveredAt;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
