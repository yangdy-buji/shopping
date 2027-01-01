package com.yuanyuan.trade.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.yuanyuan.common.model.CooperationMode;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

@TableName("trade_order")
public class TradeOrderRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String orderNo;
    public String parentOrderNo;
    public Long userId;
    public Long sellerId;
    public Long shopId;
    public String orderType;
    /** 业务身份编码（下单时写入，之后不变；平台 SPI 计划 A3）。V202612229010 之前的行已回填。 */
    public String bizCode;

    /** 下单快照的商家合作模式（多商家，变更 iteration-5 #1063）。 */
    public CooperationMode cooperationMode;

    public FulfillmentType fulfillmentType;
    public String billingMode;
    public String splitKey;
    public Long warehouseId;
    public DeliveryBy deliveryBy;
    public String shipMode;
    public Long pickupStoreId;
    public String pickupStoreName;
    /** 同城即时配送（cn-#170）：{@code OrderSnapshots.InstantDelivery}；其他配送方式为空。 */
    public String instantSnapshot;

    public String shippingMethod;
    public String status;
    public String flowCode;
    public String orderFlowType;
    public Integer flowVersion;
    public String stage;
    public LocalDateTime stageEnteredAt;
    public String currency;
    public BigDecimal itemAmount;
    public BigDecimal discountAmount;
    public BigDecimal freightAmount;
    public BigDecimal shippingDiscountAmount;
    public BigDecimal taxAmount;
    /** 运费的价内税额（中国站价内含税 cn-#37）；价外税站点或没有运费时为空。 */
    public BigDecimal includedFreightTax;
    /** 运费的价内税率；价外税站点或没有运费时为空。 */
    public BigDecimal freightTaxRate;

    public BigDecimal regulatoryFeeAmount;
    public BigDecimal payAmount;
    public BigDecimal refundedAmount;
    public Boolean taxEstimated;
    public String payNo;
    public String receiverSnapshot;
    public Integer addressVersion;
    public String buyerRemark;
    public String aftersaleStatus;
    public LocalDateTime promisedShipBy;
    public LocalDate promisedDeliveryFrom;
    public LocalDate promisedDeliveryTo;
    public String returnPolicyVersion;
    public LocalDateTime paidAt;
    public LocalDateTime shippedAt;
    public LocalDateTime outboundAt;
    public LocalDateTime deliveredAt;
    public LocalDateTime completedAt;
    public String completeType;
    public LocalDateTime closedAt;
    public String closeReason;
    public String cancelRequestNo;
    public LocalDateTime cancelRequestedAt;
    public String cancelReason;
    public LocalDateTime autoCompleteAt;
    public Boolean autoCompleteHeld;
    public Integer postponeCount;
    public String refundStatus;
    public String extAttrs;

    /** 生效订单标的物化（order_tag 为准）。 */
    public String tags;

    /** 买家删除订单的时间：非空时买家侧不可见，后台、客服、财务与对账照常（iteration-5 #1057）。 */
    public LocalDateTime buyerDeletedAt;

    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
    public Integer version;
}
